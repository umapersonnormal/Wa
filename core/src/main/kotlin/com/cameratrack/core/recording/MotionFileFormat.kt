package com.cameratrack.core.recording

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Binary sample file (*.ctrk), little-endian, append-only so that a crash can lose at most the
 * samples that were not yet flushed.
 *
 * Header (64 bytes):
 *   0  magic "CTRKSMP\u0001" (8 bytes)
 *   8  u16 format version
 *  10  u16 record size in bytes
 *  12  u32 reserved flags
 *  16  i64 wall-clock creation time (epoch ms)
 *  24  i64 reserved
 *  32..63 reserved (zero)
 *
 * Record (version 1, 96 bytes):
 *   i64 timestampNs, i64 sessionTimeNs,
 *   f32 px,py,pz, f32 qx,qy,qz,qw, f32 pitch,yaw,roll,
 *   f32 linAcc x,y,z, f32 angVel x,y,z,
 *   u8 trackingState, u8 reserved, u16 flags, f32 confidence, i64 frameSequence
 *
 * A future version may append fields; readers use the record size from the header and ignore
 * unknown trailing bytes, so older readers never mis-parse newer files.
 */
object MotionFileFormat {
    val MAGIC = byteArrayOf('C'.code.toByte(), 'T'.code.toByte(), 'R'.code.toByte(), 'K'.code.toByte(),
        'S'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 1)
    const val VERSION = 1
    const val HEADER_SIZE = 64
    const val RECORD_SIZE = 8 + 8 + 4 * 3 + 4 * 4 + 4 * 3 + 4 * 3 + 4 * 3 + 1 + 1 + 2 + 4 + 8 // = 96

    fun writeRecord(b: ByteBuffer, s: MotionSample) {
        b.putLong(s.timestampNs); b.putLong(s.sessionTimeNs)
        b.putFloat(s.px); b.putFloat(s.py); b.putFloat(s.pz)
        b.putFloat(s.qx); b.putFloat(s.qy); b.putFloat(s.qz); b.putFloat(s.qw)
        b.putFloat(s.pitchDeg); b.putFloat(s.yawDeg); b.putFloat(s.rollDeg)
        b.putFloat(s.linAccX); b.putFloat(s.linAccY); b.putFloat(s.linAccZ)
        b.putFloat(s.angVelX); b.putFloat(s.angVelY); b.putFloat(s.angVelZ)
        b.put(s.trackingState.toByte()); b.put(0)
        b.putShort(s.flags.toShort())
        b.putFloat(s.confidence)
        b.putLong(s.frameSequence)
    }

    fun readRecord(b: ByteBuffer): MotionSample {
        val t = b.long; val st = b.long
        val px = b.float; val py = b.float; val pz = b.float
        val qx = b.float; val qy = b.float; val qz = b.float; val qw = b.float
        val pi = b.float; val ya = b.float; val ro = b.float
        val lx = b.float; val ly = b.float; val lz = b.float
        val ax = b.float; val ay = b.float; val az = b.float
        val state = b.get().toInt() and 0xFF
        b.get()
        val flags = b.short.toInt() and 0xFFFF
        val conf = b.float
        val seq = b.long
        return MotionSample(t, st, px, py, pz, qx, qy, qz, qw, pi, ya, ro, lx, ly, lz, ax, ay, az, state, flags, conf, seq)
    }

    fun header(createdEpochMs: Long): ByteBuffer {
        val b = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.put(MAGIC)
        b.putShort(VERSION.toShort())
        b.putShort(RECORD_SIZE.toShort())
        b.putInt(0)
        b.putLong(createdEpochMs)
        // Remaining header bytes are reserved (zero); the full 64 bytes are always written.
        b.position(0)
        b.limit(HEADER_SIZE)
        return b
    }

    data class Header(val version: Int, val recordSize: Int, val createdEpochMs: Long)

    fun readHeader(ch: FileChannel): Header {
        val b = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        ch.position(0)
        while (b.hasRemaining()) if (ch.read(b) < 0) throw IOException("Truncated header")
        b.flip()
        val magic = ByteArray(8)
        b.get(magic)
        if (!magic.contentEquals(MAGIC)) throw IOException("Not a CameraTrack sample file")
        val version = b.short.toInt() and 0xFFFF
        val recSize = b.short.toInt() and 0xFFFF
        b.int
        val created = b.long
        if (version > VERSION && recSize < RECORD_SIZE) throw IOException("Unsupported sample file version $version")
        if (recSize < RECORD_SIZE) throw IOException("Invalid record size $recSize")
        return Header(version, recSize, created)
    }

    data class ReadResult(val samples: List<MotionSample>, val header: Header, val truncatedBytes: Long)

    /** Reads every complete record. A partial trailing record (crash during write) is reported, not parsed. */
    fun readAll(file: File): ReadResult {
        RandomAccessFile(file, "r").use { raf ->
            val ch = raf.channel
            val h = readHeader(ch)
            val payload = ch.size() - HEADER_SIZE
            val n = (payload / h.recordSize).toInt()
            val truncated = payload - n.toLong() * h.recordSize
            val out = ArrayList<MotionSample>(n)
            val chunkRecords = 4096
            val buf = ByteBuffer.allocate(chunkRecords * h.recordSize).order(ByteOrder.LITTLE_ENDIAN)
            ch.position(HEADER_SIZE.toLong())
            var remaining = n
            while (remaining > 0) {
                val k = minOf(chunkRecords, remaining)
                buf.clear(); buf.limit(k * h.recordSize)
                while (buf.hasRemaining()) if (ch.read(buf) < 0) throw IOException("Unexpected EOF")
                buf.flip()
                repeat(k) {
                    val start = buf.position()
                    out.add(readRecord(buf))
                    buf.position(start + h.recordSize)
                }
                remaining -= k
            }
            return ReadResult(out, h, truncated)
        }
    }

    /** Removes a partial trailing record so that appending can continue safely. Returns record count. */
    fun repair(file: File): Int {
        RandomAccessFile(file, "rw").use { raf ->
            val ch = raf.channel
            if (ch.size() < HEADER_SIZE) throw IOException("File too short to contain a header")
            val h = readHeader(ch)
            val payload = ch.size() - HEADER_SIZE
            val n = payload / h.recordSize
            ch.truncate(HEADER_SIZE + n * h.recordSize)
            ch.force(true)
            return n.toInt()
        }
    }
}

/**
 * Append-only writer with explicit checkpointing. Not thread-safe: owned by the recorder's
 * writer thread.
 */
class MotionFileWriter(val file: File, createdEpochMs: Long, append: Boolean = false) : Closeable {
    private val raf = RandomAccessFile(file, "rw")
    private val ch: FileChannel = raf.channel
    private val buf = ByteBuffer.allocate(MotionFileFormat.RECORD_SIZE * 512).order(ByteOrder.LITTLE_ENDIAN)
    var recordsWritten = 0L
        private set
    var bytesSynced = 0L
        private set

    init {
        if (append && ch.size() >= MotionFileFormat.HEADER_SIZE) {
            val h = MotionFileFormat.readHeader(ch)
            val n = (ch.size() - MotionFileFormat.HEADER_SIZE) / h.recordSize
            ch.truncate(MotionFileFormat.HEADER_SIZE + n * h.recordSize)
            ch.position(ch.size())
            recordsWritten = n
        } else {
            ch.truncate(0)
            ch.position(0)
            val h = MotionFileFormat.header(createdEpochMs)
            while (h.hasRemaining()) ch.write(h)
            ch.force(true)
        }
    }

    fun append(s: MotionSample) {
        if (buf.remaining() < MotionFileFormat.RECORD_SIZE) flush()
        MotionFileFormat.writeRecord(buf, s)
        recordsWritten++
    }

    /** Writes buffered records to the OS. */
    fun flush() {
        buf.flip()
        while (buf.hasRemaining()) ch.write(buf)
        buf.clear()
    }

    /** Flush + fsync: data survives process death and power loss after this returns. */
    fun checkpoint() {
        flush()
        ch.force(false)
        bytesSynced = ch.size()
    }

    override fun close() {
        try {
            checkpoint()
        } finally {
            raf.close()
        }
    }
}

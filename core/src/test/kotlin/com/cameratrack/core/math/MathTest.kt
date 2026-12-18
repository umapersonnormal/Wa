package com.cameratrack.core.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.random.Random

class MathTest {
    private val eps = 1e-9
    private val rnd = Random(42)

    private fun randomQ(): Quaternion =
        Quaternion(rnd.nextDouble(-1.0, 1.0), rnd.nextDouble(-1.0, 1.0), rnd.nextDouble(-1.0, 1.0), rnd.nextDouble(-1.0, 1.0)).normalized()

    private fun randomV() = Vector3(rnd.nextDouble(-5.0, 5.0), rnd.nextDouble(-5.0, 5.0), rnd.nextDouble(-5.0, 5.0))

    @Test
    fun quaternionMultiplicationMatchesMatrixProduct() {
        repeat(100) {
            val a = randomQ(); val b = randomQ()
            assertTrue((a * b).toMatrix3().approxEquals(a.toMatrix3() * b.toMatrix3(), 1e-9))
        }
    }

    @Test
    fun quaternionMultiplicationKnownValue() {
        val rx = Quaternion.fromAxisAngle(Vector3.UNIT_X, PI / 2)
        val ry = Quaternion.fromAxisAngle(Vector3.UNIT_Y, PI / 2)
        // Apply rx first then ry: x axis stays x under rx, then ry maps x -> -z
        val v = (ry * rx).rotate(Vector3.UNIT_X)
        assertTrue(v.approxEquals(Vector3(0.0, 0.0, -1.0), 1e-12))
        // y -> (rx) z -> (ry) x
        assertTrue((ry * rx).rotate(Vector3.UNIT_Y).approxEquals(Vector3.UNIT_X, 1e-12))
    }

    @Test
    fun quaternionInverseAndNormalization() {
        repeat(50) {
            val q = randomQ()
            assertTrue((q * q.inverse()).approxEquals(Quaternion.IDENTITY, 1e-12))
            val scaled = Quaternion(q.x * 3, q.y * 3, q.z * 3, q.w * 3)
            assertEquals(1.0, scaled.normalized().norm(), 1e-12)
            assertTrue((scaled * scaled.inverse()).approxEquals(Quaternion.IDENTITY, 1e-12))
        }
    }

    @Test
    fun rotateVectorMatchesMatrix() {
        repeat(50) {
            val q = randomQ(); val v = randomV()
            assertTrue(q.rotate(v).approxEquals(q.toMatrix3() * v, 1e-9))
        }
    }

    @Test
    fun matrixQuaternionRoundTrip() {
        repeat(200) {
            val q = randomQ()
            assertTrue(Quaternion.fromMatrix3(q.toMatrix3()).approxEquals(q, 1e-12))
        }
        // 180 degree rotations (trace edge cases)
        for (axis in listOf(Vector3.UNIT_X, Vector3.UNIT_Y, Vector3.UNIT_Z, Vector3(1.0, 1.0, 0.0))) {
            val q = Quaternion.fromAxisAngle(axis, PI)
            assertTrue(Quaternion.fromMatrix3(q.toMatrix3()).approxEquals(q, 1e-12))
        }
    }

    @Test
    fun slerpEndpointsMidpointAndShortestPath() {
        val a = Quaternion.IDENTITY
        val b = Quaternion.fromAxisAngle(Vector3.UNIT_Z, PI / 2)
        assertTrue(Quaternion.slerp(a, b, 0.0).approxEquals(a))
        assertTrue(Quaternion.slerp(a, b, 1.0).approxEquals(b))
        assertTrue(Quaternion.slerp(a, b, 0.5).approxEquals(Quaternion.fromAxisAngle(Vector3.UNIT_Z, PI / 4), 1e-12))
        // -b is the same rotation: slerp must take the short way
        assertTrue(Quaternion.slerp(a, -b, 0.5).approxEquals(Quaternion.fromAxisAngle(Vector3.UNIT_Z, PI / 4), 1e-12))
        // constant angular velocity
        val q1 = Quaternion.slerp(a, b, 0.25); val q3 = Quaternion.slerp(a, b, 0.75)
        assertEquals(PI / 8, a.angleTo(q1), 1e-9)
        assertEquals(3 * PI / 8, a.angleTo(q3), 1e-9)
        // nearly identical quaternions
        val c = Quaternion.fromAxisAngle(Vector3.UNIT_X, 1e-6)
        assertTrue(Quaternion.slerp(a, c, 0.5).approxEquals(Quaternion.fromAxisAngle(Vector3.UNIT_X, 5e-7), 1e-12))
    }

    @Test
    fun matrix4MultiplicationAndRigidInverse() {
        repeat(50) {
            val p = Pose3D(randomV(), randomQ())
            val m = p.toMatrix4()
            assertTrue((m * m.rigidInverse()).approxEquals(Matrix4.IDENTITY, 1e-9))
            val v = randomV()
            assertTrue(m.transformPoint(v).approxEquals(p.transformPoint(v), 1e-9))
        }
        val a = Pose3D(randomV(), randomQ()); val b = Pose3D(randomV(), randomQ())
        assertTrue((a.toMatrix4() * b.toMatrix4()).approxEquals((a * b).toMatrix4(), 1e-9))
    }

    @Test
    fun poseInversion() {
        repeat(50) {
            val p = Pose3D(randomV(), randomQ())
            assertTrue((p * p.inverse()).approxEquals(Pose3D.IDENTITY, 1e-9, 1e-12))
            assertTrue((p.inverse() * p).approxEquals(Pose3D.IDENTITY, 1e-9, 1e-12))
            assertTrue(Pose3D.fromMatrix4(p.toMatrix4().rigidInverse()).approxEquals(p.inverse(), 1e-9, 1e-12))
        }
    }

    @Test
    fun relativePoseCalculation() {
        val initial = Pose3D(Vector3(2.0, 1.5, -3.0), Quaternion.fromAxisAngle(Vector3.UNIT_Y, 0.7))
        // relative of initial to itself: origin + identity
        val r0 = TransformUtils.relativePose(initial, initial)
        assertTrue(r0.approxEquals(Pose3D.IDENTITY, 1e-12, 1e-12))
        // move 1 m along the initial camera's forward (-Z local)
        val fwd = initial.rotation.rotate(Vector3(0.0, 0.0, -1.0))
        val moved = Pose3D(initial.position + fwd, initial.rotation)
        val r1 = TransformUtils.relativePose(initial, moved)
        assertTrue(r1.position.approxEquals(Vector3(0.0, 0.0, -1.0), 1e-12))
        assertTrue(r1.rotation.approxEquals(Quaternion.IDENTITY, 1e-12))
        // compose back
        repeat(50) {
            val cur = Pose3D(randomV(), randomQ())
            val rel = TransformUtils.relativePose(initial, cur)
            assertTrue((initial * rel).approxEquals(cur, 1e-9, 1e-12))
        }
    }

    @Test
    fun eulerRoundTripAllOrders() {
        for (order in EulerOrder.entries) {
            repeat(200) {
                val q = randomQ()
                val e = TransformUtils.toEuler(q, order)
                val back = TransformUtils.fromEuler(e)
                assertTrue("order $order q=$q e=$e back=$back", back.approxEquals(q, 1e-9))
            }
            // gimbal lock cases
            for (b in listOf(PI / 2, -PI / 2)) {
                val e = EulerAngles(0.3, b, -0.2, order)
                val q = TransformUtils.fromEuler(e)
                val back = TransformUtils.fromEuler(TransformUtils.toEuler(q, order))
                assertTrue("gimbal $order", back.approxEquals(q, 1e-6))
            }
        }
    }

    @Test
    fun eulerCompatibilityRemovesWraps() {
        val order = EulerOrder.XYZ
        var prev = TransformUtils.toEuler(Quaternion.IDENTITY, order)
        var maxJump = 0.0
        // rotate continuously around Z for 3 turns
        for (i in 1..720) {
            val q = Quaternion.fromAxisAngle(Vector3.UNIT_Z, i * PI / 120)
            val e = TransformUtils.compatibleEuler(TransformUtils.toEuler(q, order), prev)
            maxJump = maxOf(maxJump, kotlin.math.abs(e.c - prev.c) + kotlin.math.abs(e.a - prev.a) + kotlin.math.abs(e.b - prev.b))
            assertTrue(TransformUtils.fromEuler(e).approxEquals(q, 1e-9))
            prev = e
        }
        assertTrue("jump $maxJump", maxJump < PI / 60)
        assertEquals(6 * PI, prev.c, 1e-6)
    }

    @Test
    fun pitchYawRollConventions() {
        // yaw left: +rotation about +Y
        val yaw = TransformUtils.toPitchYawRoll(Quaternion.fromAxisAngle(Vector3.UNIT_Y, Math.toRadians(30.0)))
        assertEquals(30.0, yaw.yawDeg, 1e-9); assertEquals(0.0, yaw.pitchDeg, 1e-9); assertEquals(0.0, yaw.rollDeg, 1e-9)
        val pitch = TransformUtils.toPitchYawRoll(Quaternion.fromAxisAngle(Vector3.UNIT_X, Math.toRadians(20.0)))
        assertEquals(20.0, pitch.pitchDeg, 1e-9)
        // pitch up actually looks up: forward (-Z) gets a +Y component
        assertTrue(Quaternion.fromAxisAngle(Vector3.UNIT_X, 0.3).rotate(Vector3(0.0, 0.0, -1.0)).y > 0)
        val roll = TransformUtils.toPitchYawRoll(Quaternion.fromAxisAngle(Vector3.UNIT_Z, Math.toRadians(-15.0)))
        assertEquals(-15.0, roll.rollDeg, 1e-9)
        val q = TransformUtils.fromPitchYawRoll(10.0, 50.0, -5.0)
        val pyr = TransformUtils.toPitchYawRoll(q)
        assertEquals(10.0, pyr.pitchDeg, 1e-9); assertEquals(50.0, pyr.yawDeg, 1e-9); assertEquals(-5.0, pyr.rollDeg, 1e-9)
    }

    @Test
    fun levelingRotationRemovesHeadingOnly() {
        val q = TransformUtils.fromPitchYawRoll(-12.0, 75.0, 4.0)
        val l = TransformUtils.levelingRotation(q)
        val pyr = TransformUtils.toPitchYawRoll(l)
        assertEquals(0.0, pyr.yawDeg, 1e-6)
        assertEquals(-12.0, pyr.pitchDeg, 1e-6)
        assertEquals(4.0, pyr.rollDeg, 1e-6)
    }

    @Test
    fun rotationVectorSmallAngles() {
        val q = Quaternion.fromRotationVector(1e-10, 0.0, 0.0)
        assertEquals(1.0, q.norm(), 1e-12)
        val q2 = Quaternion.fromRotationVector(0.0, 0.0, PI / 2)
        assertTrue(q2.approxEquals(Quaternion.fromAxisAngle(Vector3.UNIT_Z, PI / 2), 1e-12))
        assertEquals(sqrt(2.0) / 2, q2.w, 1e-12)
    }
}

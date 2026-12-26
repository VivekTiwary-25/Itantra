package com.chmod777.itantra.sos

import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.sos.IncomingSos.Phase
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pass enforcement ON, which is for Vivek to decide. Everything else tests the app with it off. */
class PassEnforcementTest {
    private fun world(on: Boolean = true, block: suspend TestScope.(SosWorld) -> Unit) =
        runTest { block(SosWorld(this, plan = PlanConfig(passEnforcement = on))) }

    @Test
    fun `an SOS from an app without a pass still goes through`() = world { w ->
        val asker = w.phone("asker").also { w.unproven += it }
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(5)
        assertEquals(1, helper.list.size)
        assertFalse(helper.list.single().realApp)
        assertFalse("it uses the shared alarm", helper.events.filterIsInstance<SosEvent.Asked>().single().proven)
        assertEquals(AcceptResult.ACCEPTED, w.accept(helper, asker))
        w.run(2)
        assertEquals(Phase.ACTIVE, helper.list.single().phase)
    }

    @Test
    fun `a pass that comes late gives the SOS its own alarm after all`() = world { w ->
        val asker = w.phone("asker").also { w.unproven += it }
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(5)
        w.unproven -= asker
        w.run(3)
        assertEquals(listOf(false, true), helper.events.filterIsInstance<SosEvent.Asked>().map { it.proven })
        assertEquals("another key, so that it counts as new", 2, helper.events.filterIsInstance<SosEvent.Asked>().map { it.alertKey }.toSet().size)
    }

    @Test
    fun `an unproven helper does not stop the search, and a proven one takes over`() = world { w ->
        val asker = w.phone("asker")
        val fake = w.phone("fake").also { w.unproven += it }
        asker.sos.startSos(null, "en")
        w.run(3)
        w.accept(fake, asker)
        w.run(3)
        assertEquals("the person who asked still sees that someone accepted", HelpState.COMING, asker.mine!!.help)
        val real = w.phone("real")
        w.run(12)
        assertEquals("still asking", 1, real.offersFrom(asker))
        assertTrue("and it is not told that someone is coming", real.list.single().needsSomeone)
        w.accept(real, asker)
        w.run(3)
        assertEquals(Phase.ACTIVE, real.list.single().phase)
        assertEquals(Phase.OFFERED, fake.list.single().phase)
        assertFalse("now somebody is", fake.list.single().needsSomeone)
    }

    @Test
    fun `an unproven helper cannot push out another`() = world { w ->
        val asker = w.phone("asker")
        val first = w.phone("first").also { w.unproven += it }
        val second = w.phone("second").also { w.unproven += it }
        asker.sos.startSos(null, "en")
        w.run(3)
        w.accept(first, asker)
        w.run(2)
        w.accept(second, asker)
        w.run(5)
        assertEquals(Phase.ACTIVE, first.list.single().phase)
        assertTrue(second.list.single().phase != Phase.ACTIVE)
        // The first one gives up, so the second one who is still waiting gets the place.
        first.sos.cannotGo(asker.mine!!.sosIdHex)
        w.run(3)
        assertEquals(Phase.ACTIVE, second.list.single().phase)
    }

    @Test
    fun `matching the code makes an unproven helper as good as any`() = world { w ->
        val asker = w.phone("asker")
        val fake = w.phone("fake").also { w.unproven += it }
        asker.sos.startSos(null, "en")
        w.run(3)
        w.accept(fake, asker)
        w.run(3)
        asker.sos.markNearbyVerified(asker.mine!!.sosIdHex, asker.mine!!.shortAuthString!!)
        val late = w.phone("late")
        w.run(60)
        assertEquals("the search is over", 0, late.offersFrom(asker))
        assertEquals(HelpState.HERE, asker.mine!!.help)
    }

    @Test
    fun `switched off, an app without a pass is only marked`() = world(on = false) { w ->
        val asker = w.phone("asker").also { w.unproven += it }
        val helper = w.phone("helper").also { w.unproven += it }
        asker.sos.startSos(null, "en")
        w.run(3)
        assertTrue(helper.events.filterIsInstance<SosEvent.Asked>().single().proven)
        w.accept(helper, asker)
        w.run(3)
        val late = w.phone("late")
        w.run(60)
        assertEquals(0, late.offersFrom(asker))
    }
}

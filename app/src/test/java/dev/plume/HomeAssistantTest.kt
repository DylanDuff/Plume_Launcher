package dev.plume

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAssistantTest {
    private fun e(id: String, state: String = "off", name: String = id, brightness: Int? = null) = HomeAssistant.Entity(id, name, state, brightness)

    @Test fun onlySupportedDomainsHaveAKind() {
        assertEquals(HomeAssistant.Kind.LIGHT, HomeAssistant.kind("light.desk"))
        assertEquals(HomeAssistant.Kind.SWITCH, HomeAssistant.kind("input_boolean.guest_mode"))
        assertNull(HomeAssistant.kind("climate.living_room")) // follows in the next version
        assertNull(HomeAssistant.kind("sensor.temperature"))
        assertNull(HomeAssistant.kind("nonsense"))
    }

    @Test fun togglesToggleAndScenesTurnOn() {
        assertEquals("light" to "toggle", HomeAssistant.service(e("light.desk")))
        assertEquals("input_boolean" to "toggle", HomeAssistant.service(e("input_boolean.guest")))
        assertEquals("script" to "toggle", HomeAssistant.service(e("script.movie_time")))
        assertEquals("scene" to "turn_on", HomeAssistant.service(e("scene.evening")))
        assertNull(HomeAssistant.service(e("climate.lounge")))
    }

    @Test fun pressingFlipsTogglesAndLeavesScenes() {
        assertTrue(HomeAssistant.on(HomeAssistant.pressed(e("light.desk", "off"))))
        val off = HomeAssistant.pressed(e("light.desk", "on", brightness = 200))
        assertFalse(HomeAssistant.on(off))
        assertNull("an unlit light has no brightness", off.brightness)
        val scene = e("scene.evening", "2026-12-05T03:00:00+00:00")
        assertEquals(scene.state, HomeAssistant.pressed(scene).state)
        assertFalse("a scene is never on", HomeAssistant.on(e("scene.evening", "on")))
    }

    @Test fun brightnessReadsAsHomeAssistantsPercent() {
        assertEquals(100, HomeAssistant.percent(255))
        assertEquals(50, HomeAssistant.percent(128))
        assertEquals(1, HomeAssistant.percent(1))
        assertEquals(1, HomeAssistant.percent(0))
    }

    @Test fun sortedByKindThenName() {
        val list = HomeAssistant.sorted(listOf(e("scene.b", name = "b"), e("light.z", name = "Zed"), e("switch.a", name = "a"), e("light.a", name = "apple")))
        assertEquals(listOf("light.a", "light.z", "switch.a", "scene.b"), list.map { it.id })
    }

    @Test fun chosenDevicesRoundTripAndDropUnsupported() {
        val saved = HomeAssistant.formatDevices(listOf(HomeAssistant.Device("light.desk", "Desk\tlamp"), HomeAssistant.Device("fan.attic", "Attic")))
        val back = HomeAssistant.parseDevices(saved + "\nclimate.lounge\tLounge\n\nswitch.kettle")
        assertEquals(listOf("light.desk", "fan.attic", "switch.kettle"), back.map { it.id })
        assertEquals("Desk lamp", back[0].name)
        assertEquals("a device kept without a name gets one from its id", "Kettle", back[2].name)
        assertTrue(HomeAssistant.parseDevices(null).isEmpty())
    }

    @Test fun unavailableIsNotAvailable() {
        assertFalse(HomeAssistant.available(e("light.desk", "unavailable")))
        assertTrue(HomeAssistant.available(e("scene.x", "unknown"))) // a scene never set has no state yet
    }
}

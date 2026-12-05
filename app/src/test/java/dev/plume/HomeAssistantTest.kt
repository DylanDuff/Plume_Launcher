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
        assertEquals(HomeAssistant.Kind.CLIMATE, HomeAssistant.kind("climate.living_room"))
        assertNull(HomeAssistant.kind("media_player.tv"))
        assertNull(HomeAssistant.kind("sensor.temperature"))
        assertNull(HomeAssistant.kind("nonsense"))
    }

    @Test fun quickActionsToggleTurnScenesOnAndSwitchClimate() {
        fun call(d: String, sv: String, data: Map<String, Any> = emptyMap()) = HomeAssistant.Call(d, sv, data)
        assertEquals(call("light", "toggle"), HomeAssistant.quick(e("light.desk")))
        assertEquals(call("input_boolean", "toggle"), HomeAssistant.quick(e("input_boolean.guest")))
        assertEquals(call("script", "toggle"), HomeAssistant.quick(e("script.movie_time")))
        assertEquals(call("scene", "turn_on"), HomeAssistant.quick(e("scene.evening")))
        assertNull(HomeAssistant.quick(e("sensor.temperature")))
        // Climate with turn_on/turn_off (features 128 + 256), and one without, which goes by its mode.
        val aircon = e("climate.aircon", "cool").copy(hvacModes = listOf("off", "heat", "cool"), features = 387)
        assertEquals(call("climate", "turn_off"), HomeAssistant.quick(aircon))
        assertEquals(call("climate", "turn_on"), HomeAssistant.quick(aircon.copy(state = "off")))
        val old = aircon.copy(features = 1)
        assertEquals(call("climate", "set_hvac_mode", mapOf("hvac_mode" to "off")), HomeAssistant.quick(old))
        assertEquals(call("climate", "set_hvac_mode", mapOf("hvac_mode" to "heat")), HomeAssistant.quick(old.copy(state = "off")))
    }

    @Test fun climateIsOnInAnyModeButOff() {
        assertTrue(HomeAssistant.on(e("climate.aircon", "cool")))
        assertTrue(HomeAssistant.on(e("climate.aircon", "heat_cool")))
        assertFalse(HomeAssistant.on(e("climate.aircon", "off")))
        assertFalse(HomeAssistant.on(e("climate.aircon", "unavailable")))
        assertFalse(HomeAssistant.on(HomeAssistant.pressed(e("climate.aircon", "cool"))))
    }

    @Test fun brightnessStepsByTensAndLightsFromOff() {
        assertEquals(10, HomeAssistant.brightnessStep(e("light.desk", "off"), 1))
        assertEquals(10, HomeAssistant.brightnessStep(e("light.desk", "off"), -1))
        assertEquals(70, HomeAssistant.brightnessStep(e("light.desk", "on", brightness = 153), 1)) // 60%
        assertEquals(100, HomeAssistant.brightnessStep(e("light.desk", "on", brightness = 255), 1))
        assertEquals(10, HomeAssistant.brightnessStep(e("light.desk", "on", brightness = 20), -1))
    }

    @Test fun kelvinAndTemperatureStepWithinRange() {
        val bulb = e("light.bulb", "on").copy(kelvin = 2700, minKelvin = 2100, maxKelvin = 6535)
        assertEquals(3100, HomeAssistant.kelvinStep(bulb, 1))
        assertEquals(2300, HomeAssistant.kelvinStep(bulb, -1))
        assertEquals(2100, HomeAssistant.kelvinStep(bulb.copy(kelvin = 2200), -1))
        val aircon = e("climate.aircon", "cool").copy(target = 23.0, minTemp = 7.0, maxTemp = 35.0)
        assertEquals(23.5, HomeAssistant.temperatureStep(aircon, 1), 0.0)
        assertEquals(22.0, HomeAssistant.temperatureStep(aircon.copy(tempStep = 1.0), -1), 0.0)
        assertEquals(35.0, HomeAssistant.temperatureStep(aircon.copy(target = 35.0), 1), 0.0)
    }

    @Test fun cyclesWrapAndTemperaturesReadAsGoogleHomes() {
        assertEquals("heat", HomeAssistant.cycle(listOf("off", "heat", "cool"), "off", 1))
        assertEquals("cool", HomeAssistant.cycle(listOf("off", "heat", "cool"), "off", -1))
        assertEquals("off", HomeAssistant.cycle(listOf("off", "heat", "cool"), "unknown", 1))
        assertNull(HomeAssistant.cycle(emptyList(), "x", 1))
        assertEquals("23°", HomeAssistant.degrees(23.0))
        assertEquals("23.5°", HomeAssistant.degrees(23.5))
        assertEquals("Heat cool", HomeAssistant.words("heat_cool"))
    }

    @Test fun theNearestHueNamesTheColourAndWhiteHasNone() {
        assertEquals(0, HomeAssistant.hueIndex(e("light.a", "on").copy(hue = 350f, colorMode = "hs")))
        assertEquals(5, HomeAssistant.hueIndex(e("light.a", "on").copy(hue = 240f, colorMode = "xy")))
        assertEquals(-1, HomeAssistant.hueIndex(e("light.a", "on").copy(hue = 30f, colorMode = "color_temp")))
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
        val back = HomeAssistant.parseDevices(saved + "\nmedia_player.tv\tTV\n\nswitch.kettle")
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

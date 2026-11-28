package dev.plume

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnsplashTest {
    @Test fun topicChoiceKeepsIdAndTitle() {
        val choice = Unsplash.topicChoice(Unsplash.Topic("bo8jQKTaE0Y", "Wallpapers: 4K", null))
        assertEquals("unsplash:bo8jQKTaE0Y:Wallpapers: 4K", choice)
        assertEquals("bo8jQKTaE0Y", Unsplash.topicId(choice))
        assertEquals("Wallpapers: 4K", Unsplash.topicTitle(choice))
        assertTrue(Unsplash.isChoice(choice))
        assertTrue(Unsplash.isChoice(Unsplash.PHOTO + "abc"))
        assertFalse(Unsplash.isChoice("bing"))
    }

    @Test fun accessKeyShape() {
        assertTrue(Unsplash.field.valid("Ab3_-defghijklmnopqrstuvwxyz0123456789ABCDE"))
        assertFalse(Unsplash.field.valid("short"))
        assertFalse(Unsplash.field.valid("has spaces in it and is long enough"))
        assertFalse(Unsplash.field.valid("a".repeat(65)))
    }
}

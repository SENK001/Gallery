package com.senk.gallery.data.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartCategoryTest {

    private fun label(text: String, confidence: Float = 0.9f) = LabelResult(text, confidence)

    @Test
    fun `person label maps to person`() {
        assertEquals(SmartCategory.PERSON, SmartCategory.resolve(listOf(label("Person"))))
    }

    @Test
    fun `animal label maps to animal`() {
        assertEquals(
            SmartCategory.ANIMAL,
            SmartCategory.resolve(listOf(label("Shetland sheepdog"))),
        )
    }

    @Test
    fun `food label maps to food`() {
        assertEquals(SmartCategory.FOOD, SmartCategory.resolve(listOf(label("Pizza"))))
    }

    @Test
    fun `scenery label maps to scenery`() {
        assertEquals(SmartCategory.SCENERY, SmartCategory.resolve(listOf(label("Sunset"))))
    }

    @Test
    fun `building label maps to building`() {
        assertEquals(SmartCategory.BUILDING, SmartCategory.resolve(listOf(label("Skyscraper"))))
    }

    @Test
    fun `vehicle label maps to vehicle`() {
        assertEquals(SmartCategory.VEHICLE, SmartCategory.resolve(listOf(label("Motorcycle"))))
    }

    @Test
    fun `plant label maps to plant`() {
        assertEquals(SmartCategory.PLANT, SmartCategory.resolve(listOf(label("Flower"))))
    }

    @Test
    fun `document label maps to document`() {
        assertEquals(SmartCategory.DOCUMENT, SmartCategory.resolve(listOf(label("Screenshot"))))
    }

    @Test
    fun `hot dog is food not animal`() {
        // 关键负控：标签表里有 "Hot dog" 与 "Dog"，精确匹配才能避免误归为动物。
        assertEquals(SmartCategory.FOOD, SmartCategory.resolve(listOf(label("Hot dog"))))
    }

    @Test
    fun `label matching is case insensitive`() {
        assertEquals(SmartCategory.PERSON, SmartCategory.resolve(listOf(label("person"))))
    }

    @Test
    fun `low confidence label is ignored`() {
        assertNull(SmartCategory.resolve(listOf(label("Person", confidence = 0.3f))))
    }

    @Test
    fun `highest confidence label wins`() {
        val category = SmartCategory.resolve(
            listOf(
                label("Person", confidence = 0.6f),
                label("Pizza", confidence = 0.95f),
            ),
        )
        assertEquals(SmartCategory.FOOD, category)
    }

    @Test
    fun `unknown label returns null`() {
        assertNull(SmartCategory.resolve(listOf(label("Aurora Borealis Random"))))
    }

    @Test
    fun `empty labels return null`() {
        assertNull(SmartCategory.resolve(emptyList()))
    }

    @Test
    fun `code lookup works`() {
        assertEquals(SmartCategory.PERSON, SmartCategory.fromCode("person"))
        assertNull(SmartCategory.fromCode("unknown"))
        assertNull(SmartCategory.fromCode(null))
    }
}

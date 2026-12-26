package com.achooluv.nikonlink.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudParamPrefetchTest {

    private fun recipe(id: String, params: Map<String, String> = emptyMap()) = CloudRecipe(
        id = id,
        name = "$id by Test",
        cameraName = "Test",
        author = "Test",
        date = "2026-11-27",
        coverUrl = "",
        params = params,
    )

    @Test
    fun `fetched parameters fill only recipes that were missing them`() {
        val existing = mapOf("contrast" to "+10")
        val recipes = listOf(recipe("a"), recipe("b", existing), recipe("c"))
        val merged = recipesWithFetchedParams(
            recipes,
            mapOf(
                "a" to mapOf("contrast" to "+35", "saturation" to "+20"),
                "b" to mapOf("contrast" to "-99"),
            ),
        )

        assertEquals(mapOf("contrast" to "+35", "saturation" to "+20"), merged[0].params)
        assertEquals("already cached parameters stay untouched", existing, merged[1].params)
        assertTrue("a failed detail fetch keeps the recipe without params", merged[2].params.isEmpty())
        assertEquals("c", merged[2].id)
    }

    @Test
    fun `empty fetch results never overwrite existing parameters`() {
        val existing = mapOf("contrast" to "+10")
        val merged = recipesWithFetchedParams(
            listOf(recipe("b", existing)),
            mapOf("b" to emptyMap()),
        )
        assertEquals(existing, merged.single().params)
    }
}

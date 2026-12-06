package com.commando.app.data.repository

// AI assistance: Claude Code.
import com.commando.app.data.repository.catalogue.ENGLISH_CATALOGUE_DESCRIPTORS
import com.commando.app.data.repository.catalogue.ENGLISH_CATALOGUE_WORDS
import com.commando.app.data.repository.catalogue.normalizeProductSearchText
import com.commando.app.data.repository.catalogue.productSearchTerms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductSearchSynonymsTest {

  @Test
  fun productSearchTerms_mapsEnglishStaplesToCatalogueWords() {
    assertEquals(listOf("lait"), productSearchTerms("milk"))
    assertEquals(listOf("pates"), productSearchTerms("Pasta"))
    assertEquals(listOf("oeuf"), productSearchTerms("EGGS"))
    assertEquals(listOf("lait", "chocolat"), productSearchTerms("milk chocolate"))
    assertEquals(listOf("jus", "pomme"), productSearchTerms("juice, apple"))
  }

  @Test
  fun productSearchTerms_expandsMultiWordStaplesAndDropsDuplicates() {
    assertEquals(listOf("pomme", "terre"), productSearchTerms("potatoes"))
    assertEquals(listOf("petits", "pois"), productSearchTerms("peas"))
    assertEquals(listOf("lait"), productSearchTerms("milk lait"))
    assertEquals(
        listOf("pomme", "terre", "aa", "bb", "cc"),
        productSearchTerms("potato aa bb cc dd"),
    )
  }

  @Test
  fun productSearchTerms_mapsEnglishPluralsAndDescribingWords() {
    assertEquals(listOf("fromage"), productSearchTerms("cheeses"))
    assertEquals(listOf("tomate"), productSearchTerms("tomatoes"))
    assertEquals(listOf("cerise"), productSearchTerms("cherries"))
    assertEquals(listOf("brosse", "dents"), productSearchTerms("toothbrushes"))
    assertEquals(listOf("lait", "entier"), productSearchTerms("whole milk"))
    assertEquals(listOf("chocolat", "noir"), productSearchTerms("dark chocolate"))
    // Next to an untranslated word, a descriptor keeps its English form.
    assertEquals(listOf("tea", "green"), productSearchTerms("green tea"))
    assertEquals(listOf("wheat", "whole"), productSearchTerms("whole wheat"))
    assertEquals(listOf("frozen"), productSearchTerms("frozen"))
    // A plural only maps through a mapped singular.
    assertEquals(listOf("oranges"), productSearchTerms("oranges"))
  }

  @Test
  fun productSearchTerms_avoidsAmbiguousFrenchPrefixesAndUsesSingularPrefixes() {
    assertEquals(
        listOf("salt", "garlic", "wine", "tea", "cabbage"),
        productSearchTerms("salt garlic wine tea cabbage"),
    )
    assertEquals(
        listOf("biscuit", "haricot", "nouille"),
        productSearchTerms("cookies beans noodles"),
    )
  }

  @Test
  fun productSearchTerms_keepsFrenchPartialAndUnknownWords() {
    assertEquals(listOf("lait", "entier"), productSearchTerms("Lait entier"))
    // Only whole words map: a prefix typed so far, or a longer word, searches as typed.
    assertEquals(listOf("mil"), productSearchTerms("mil"))
    assertEquals(listOf("milky"), productSearchTerms("milky"))
    assertEquals(listOf("cereal"), productSearchTerms("cereal"))
  }

  @Test
  fun englishCatalogueDescriptors_areCatalogueWords() {
    assertTrue(ENGLISH_CATALOGUE_WORDS.keys.containsAll(ENGLISH_CATALOGUE_DESCRIPTORS))
  }

  @Test
  fun englishCatalogueWords_areNormalizedSearchableAndNotChained() {
    val searchable = Regex("[a-z0-9]{2,15}")
    ENGLISH_CATALOGUE_WORDS.forEach { (english, catalogue) ->
      assertEquals(english, normalizeProductSearchText(english))
      assertTrue(catalogue.isNotEmpty())
      catalogue.forEach { word ->
        assertTrue("$english -> $word", searchable.matches(word))
        assertEquals(word, normalizeProductSearchText(word))
        assertTrue("$english -> $word is itself mapped", word !in ENGLISH_CATALOGUE_WORDS)
      }
    }
  }
}

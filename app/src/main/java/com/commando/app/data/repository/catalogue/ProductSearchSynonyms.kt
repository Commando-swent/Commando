package com.commando.app.data.repository.catalogue

// AI assistance: Claude Code.

/**
 * English grocery words mapped to the French words the Migros and Coop catalogues use, so an
 * English query finds the staple instead of the few products that merely contain the English word
 * ("milk" otherwise matches "Lindt Milk Caramel" but not "Lait entier").
 *
 * Keys and values are already in [normalizeProductSearchText] form. A value with several words
 * requires all of them, like any multi-word query ("potatoes" finds "pommes de terre", not apples).
 * Only whole words are replaced, and English words that already prefix the French one ("cereal",
 * "salad", "sauce") are left out. Chosen by comparing catalogue matches for each pair.
 */
internal val ENGLISH_CATALOGUE_WORDS: Map<String, List<String>> =
    mapOf(
        "milk" to listOf("lait"),
        "pasta" to listOf("pates"),
        "bread" to listOf("pain"),
        "egg" to listOf("oeuf"),
        "butter" to listOf("beurre"),
        "cheese" to listOf("fromage"),
        "cream" to listOf("creme"),
        "yogurt" to listOf("yogourt"),
        "yoghurt" to listOf("yogourt"),
        "rice" to listOf("riz"),
        "flour" to listOf("farine"),
        "sugar" to listOf("sucre"),
        "oil" to listOf("huile"),
        "vinegar" to listOf("vinaigre"),
        "honey" to listOf("miel"),
        // "jam" alone prefixes "jambon" (ham).
        "jam" to listOf("confiture"),
        "coffee" to listOf("cafe"),
        "water" to listOf("eau"),
        "juice" to listOf("jus"),
        "beer" to listOf("biere"),
        "chocolate" to listOf("chocolat"),
        "apple" to listOf("pomme"),
        "banana" to listOf("banane"),
        "tomato" to listOf("tomate"),
        "onion" to listOf("oignon"),
        "carrot" to listOf("carotte"),
        "lemon" to listOf("citron"),
        "potato" to listOf("pomme", "terre"),
        "chicken" to listOf("poulet"),
        "beef" to listOf("boeuf"),
        "pork" to listOf("porc"),
        "ham" to listOf("jambon"),
        "fish" to listOf("poisson"),
        "salmon" to listOf("saumon"),
        "tuna" to listOf("thon"),
        "cereals" to listOf("cereales"),
        "cookie" to listOf("biscuit"),
        "soap" to listOf("savon"),
        "toothpaste" to listOf("dentifrice"),
        "lettuce" to listOf("salade"),
        "mushroom" to listOf("champignon"),
        "cucumber" to listOf("concombre"),
        "strawberry" to listOf("fraise"),
        "pear" to listOf("poire"),
        "grape" to listOf("raisin"),
        "nut" to listOf("noix"),
        // "pois" alone prefixes "poisson" (fish).
        "peas" to listOf("petits", "pois"),
        "bean" to listOf("haricot"),
        "sausage" to listOf("saucisse"),
        "spinach" to listOf("epinard"),
        "oat" to listOf("avoine"),
        "noodle" to listOf("nouille"),
        "meat" to listOf("viande"),
        "minced" to listOf("hache"),
        "vegetable" to listOf("legume"),
        "turkey" to listOf("dinde"),
        "veal" to listOf("veau"),
        "lamb" to listOf("agneau"),
        "shrimp" to listOf("crevette"),
        "prawn" to listOf("crevette"),
        "broccoli" to listOf("brocoli"),
        "zucchini" to listOf("courgette"),
        "eggplant" to listOf("aubergine"),
        "mustard" to listOf("moutarde"),
        "cherry" to listOf("cerise"),
        "raspberry" to listOf("framboise"),
        "blueberry" to listOf("myrtille"),
        "walnut" to listOf("noix"),
        "hazelnut" to listOf("noisette"),
        "pineapple" to listOf("ananas"),
        "watermelon" to listOf("pasteque"),
        "broth" to listOf("bouillon"),
        "toothbrush" to listOf("brosse", "dents"),
        "toilet" to listOf("toilette"),
        "paper" to listOf("papier"),
        "diaper" to listOf("couche"),
        "sponge" to listOf("eponge"),
        "tissue" to listOf("mouchoir"),
        "razor" to listOf("rasoir"),
        // Words that describe a staple, so "whole milk" or "dark chocolate" stays in French.
        "whole" to listOf("entier"),
        "dark" to listOf("noir"),
        "green" to listOf("vert"),
        "frozen" to listOf("surgele"),
    )

/**
 * Keys of [ENGLISH_CATALOGUE_WORDS] that only describe a staple. They follow the noun in the search
 * terms, so ranking uses the noun, and are translated only when a noun in the query is too.
 */
internal val ENGLISH_CATALOGUE_DESCRIPTORS = setOf("whole", "dark", "green", "frozen")

/**
 * The catalogue words to search for one normalized query [word]: the French form of the word or of
 * its English singular ("cheeses", "tomatoes", "cherries"), or the word itself.
 */
internal fun catalogueSearchWords(word: String): List<String> =
    sequenceOf(word, word.removeSuffix("s"), word.removeSuffix("es"), word.replace(PLURAL_IES, "y"))
        .firstNotNullOfOrNull(ENGLISH_CATALOGUE_WORDS::get) ?: listOf(word)

private val PLURAL_IES = Regex("ies$")

package io.github.usernamealreadytakensht.messagesapp

import java.security.SecureRandom

/**
 * Names made of four words drawn at random, offered to someone who has not chosen one: unlike
 * the model of the phone, they say nothing about the person or the device.
 */
object RandomName {
    private val random = SecureRandom()

    fun next(): String = List(4) { WORDS[random.nextInt(WORDS.size)] }
        .joinToString(" ") { word -> word.replaceFirstChar(Char::uppercaseChar) }

    internal val WORDS = listOf(
        "amber", "apple", "arrow", "aspen", "autumn", "badger", "bamboo", "basil", "beach", "birch",
        "bison", "bloom", "breeze", "brook", "cabin", "cactus", "candle", "canyon", "cedar", "cherry",
        "cliff", "cloud", "clover", "cobalt", "comet", "copper", "coral", "cotton", "coyote", "crane",
        "creek", "cricket", "crystal", "dawn", "delta", "desert", "dune", "eagle", "echo", "elm",
        "ember", "falcon", "feather", "fern", "field", "finch", "fjord", "flame", "flint", "forest",
        "fox", "frost", "garden", "ginger", "glacier", "grove", "harbor", "hawk", "hazel", "heron",
        "hill", "honey", "indigo", "iris", "island", "ivory", "ivy", "jade", "jasmine", "juniper",
        "lagoon", "lake", "lantern", "larch", "lark", "laurel", "lemon", "lichen", "lilac", "linen",
        "lotus", "lynx", "maple", "marble", "marsh", "meadow", "mesa", "mint", "mist", "moon",
        "moss", "nectar", "north", "oak", "oasis", "ocean", "olive", "onyx", "opal", "orchid",
        "otter", "owl", "panda", "pebble", "pepper", "pine", "planet", "plum", "pond", "poppy",
        "prairie", "quartz", "quill", "rain", "raven", "reef", "ridge", "river", "robin", "rose",
        "saffron", "sage", "sand", "shell", "shore", "silver", "sky", "slate", "snow", "sparrow",
        "spruce", "star", "stone", "storm", "summit", "sun", "swan", "thistle", "thunder", "tide",
        "timber", "topaz", "trail", "tulip", "tundra", "valley", "velvet", "violet", "walnut", "wave",
        "willow", "wind", "winter", "wolf", "wren", "zephyr", "quiet", "brave", "calm", "bright",
        "gentle", "swift", "merry", "noble", "proud", "lucky", "clever", "kind", "bold", "happy",
        "sunny", "misty", "golden", "rusty", "dusty", "mossy", "snowy", "windy", "stormy", "salty",
        "smoky", "silent", "hidden", "little", "grand", "early", "late", "warm", "cool", "crisp",
        "fresh", "wild", "lone", "twin",
    )
}

package io.github.usernamealreadytakensht.messagesapp.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.usernamealreadytakensht.messagesapp.EmojiRuns
import io.github.usernamealreadytakensht.messagesapp.R

/**
 * OpenMoji, the emoji font that comes inside the app: emojis look the same on every phone,
 * whatever its make, and nothing is fetched to draw them.
 */
val OpenMoji = FontFamily(Font(R.font.openmoji))

/** [text] with its emojis set in [OpenMoji]; everything else keeps the font it had. */
fun withEmojis(text: AnnotatedString): AnnotatedString {
    val runs = EmojiRuns.find(text.text)
    if (runs.isEmpty()) return text
    return buildAnnotatedString {
        append(text)
        for (run in runs) addStyle(SpanStyle(fontFamily = OpenMoji), run.first, run.last + 1)
    }
}

fun withEmojis(text: String): AnnotatedString = withEmojis(AnnotatedString(text))

/** Shows the emojis of a field being typed in the way they will look once sent. */
val EmojiTransformation = VisualTransformation { text -> TransformedText(withEmojis(text), OffsetMapping.Identity) }

/** One tab of the picker: what it is called, and its emojis in their usual order. */
private class EmojiGroup(val label: Int, val emojis: List<String>)

private val GROUP_LABELS = mapOf(
    "smileys-emotion" to R.string.emoji_smileys,
    "people-body" to R.string.emoji_people,
    "animals-nature" to R.string.emoji_animals,
    "food-drink" to R.string.emoji_food,
    "travel-places" to R.string.emoji_travel,
    "activities" to R.string.emoji_activities,
    "objects" to R.string.emoji_objects,
    "symbols" to R.string.emoji_symbols,
    "flags" to R.string.emoji_flags,
)

@Volatile
private var catalog: List<EmojiGroup>? = null

/** The emojis the font can draw, by group. Read once from the list that comes with the app. */
private fun emojiCatalog(context: Context): List<EmojiGroup> =
    catalog ?: context.assets.open("emoji.txt").bufferedReader().useLines { lines ->
        lines.mapNotNull { line ->
            val label = GROUP_LABELS[line.substringBefore('\t')] ?: return@mapNotNull null
            EmojiGroup(label, line.substringAfter('\t').split(' ').filter(String::isNotEmpty))
        }.toList()
    }.also { catalog = it }

/** The emojis to choose from, a group at a time. [onPick] is called with the one tapped. */
@Composable
fun EmojiPanel(onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val groups = remember { emojiCatalog(context) }
    var shown by rememberSaveable { mutableIntStateOf(0) }
    val group = groups.getOrNull(shown) ?: return

    Column(
        modifier
            .fillMaxWidth()
            .height(PANEL_HEIGHT)
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
            groups.forEachIndexed { index, tab ->
                val label = stringResource(tab.label)
                Box(
                    Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (index == shown) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer
                        )
                        .clickable(role = Role.Tab) { shown = index }
                        .semantics {
                            contentDescription = label
                            selected = index == shown
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    // A group goes by its first emoji, as on any emoji keyboard.
                    Text(tab.emojis.first(), Modifier.clearAndSetSemantics {}, fontFamily = OpenMoji, fontSize = 22.sp)
                }
            }
        }
        // A group starts at its top, wherever the one before was left.
        key(shown) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(CELL),
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp),
            ) {
                items(group.emojis) { emoji ->
                    Box(
                        Modifier
                            .height(CELL)
                            .clip(CircleShape)
                            .clickable { onPick(emoji) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontFamily = OpenMoji, fontSize = 28.sp)
                    }
                }
            }
        }
    }
}

/** The button that opens the picker, and brings the keyboard back once it is open. */
@Composable
fun EmojiButton(open: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(if (open) R.string.emoji_keyboard else R.string.emoji_open)
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (open) KEYBOARD else SMILE,
            Modifier.clearAndSetSemantics {},
            fontFamily = OpenMoji,
            fontSize = 26.sp,
        )
    }
}

private val PANEL_HEIGHT = 280.dp
private val CELL = 44.dp
private const val SMILE = "\uD83D\uDE42"
private const val KEYBOARD = "\u2328\uFE0F"

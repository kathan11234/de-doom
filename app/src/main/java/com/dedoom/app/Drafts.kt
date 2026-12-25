package com.dedoom.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * Edits left unsaved when their page or sheet closes, so Back, a dock tab or a slip of the finger loses nothing:
 * the next time it opens they are there again. In memory only, until the app is closed. Unit-tested in DraftsTest.
 */
object Drafts {
    private class Draft(val base: String, val text: String)

    private val all = HashMap<String, Draft>()

    /** The draft under [key], as long as what is stored is still the [base] it was made from. */
    fun get(key: String, base: String): String? = all[key]?.takeIf { it.base == base }?.text

    /** Keeps [text]; the same as [base] means there is nothing unsaved. */
    fun put(key: String, base: String, text: String) {
        if (text == base) all.remove(key) else all[key] = Draft(base, text)
    }

    fun drop(key: String) { all.remove(key) }
}

/** An edited value that outlives its page ([Drafts]). It starts again from [base] when the stored value changes. */
@Composable
fun rememberDraft(key: String, base: String): MutableState<String> {
    val state = rememberSaveable(key, base) { mutableStateOf(Drafts.get(key, base) ?: base) }
    return object : MutableState<String> by state {
        override var value: String
            get() = state.value
            set(v) { state.value = v; Drafts.put(key, base, v) }
    }
}

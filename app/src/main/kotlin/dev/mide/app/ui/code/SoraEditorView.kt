package dev.mide.app.ui.code

import android.content.Context
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import dev.mide.app.data.settings.EditorPrefs
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.subscribeAlways
import org.eclipse.tm4e.core.registry.IThemeSource

private object TextMateInitializer {
    private var ready = false

    fun ensure(context: Context) {
        if (ready) return
        ready = true
        runCatching {
            FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(context.applicationContext.assets))
            val registry = ThemeRegistry.getInstance()
            val path = "textmate/darcula.json"
            registry.loadTheme(
                ThemeModel(
                    IThemeSource.fromInputStream(
                        FileProviderRegistry.getInstance().tryGetInputStream(path), path, null,
                    ),
                    "darcula",
                ).apply { isDark = true }
            )
            registry.setTheme("darcula")
            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
        }
    }

    fun scopeFor(fileName: String): String? = when (fileName.substringAfterLast('.').lowercase()) {
        "kt", "kts" -> "source.kotlin"
        "java" -> "source.java"
        "py" -> "source.python"
        "js", "jsx", "ts", "tsx", "mjs", "cjs", "json" -> "source.js"
        "html", "htm", "xml" -> "text.html.basic"
        "md", "markdown" -> "text.html.markdown"
        "lua" -> "source.lua"
        else -> null
    }
}

/** Native Sora Editor embedded in Compose with TextMate syntax highlighting. */
@Composable
fun SoraEditorView(
    fileName: String,
    text: String,
    prefs: EditorPrefs,
    onTextChange: (String) -> Unit,
    findSignal: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContextSafe()
    var changeCallback by remember { mutableStateOf<(String) -> Unit>({}) }
    var findCallback by remember { mutableStateOf<() -> Unit>({}) }
    var lastFindSignal by remember { mutableStateOf(findSignal) }
    var lastScope by remember { mutableStateOf<String?>(null) }

    val editor = remember(context) {
        TextMateInitializer.ensure(context)
        CodeEditor(context).apply {
            typefaceText = Typeface.MONOSPACE
            colorScheme = TextMateColorScheme.create(ThemeRegistry.getInstance())
            val view = this
            subscribeAlways<ContentChangeEvent> {
                changeCallback(view.text.toString())
            }
        }
    }
    DisposableEffect(editor) { onDispose { editor.release() } }

    AndroidView(
        factory = { editor },
        modifier = modifier,
        update = { view ->
            changeCallback = onTextChange
            findCallback = { view.beginSearchMode() }
            view.setTextSize(prefs.fontSize.toFloat())
            view.isWordwrap = prefs.wordWrap
            view.isLineNumberEnabled = prefs.showLineNumbers
            if (view.text.toString() != text) {
                view.setText(text, null)
            }
            val scope = TextMateInitializer.scopeFor(fileName)
            if (lastScope != scope) {
                lastScope = scope
                val language = if (scope != null) {
                    runCatching { TextMateLanguage.create(scope, true) }.getOrNull() ?: EmptyLanguage()
                } else EmptyLanguage()
                view.setEditorLanguage(language)
            }
            if (findSignal != lastFindSignal) {
                lastFindSignal = findSignal
                findCallback()
            }
        },
    )
}

@Composable
private fun LocalContextSafe(): Context =
    androidx.compose.ui.platform.LocalContext.current

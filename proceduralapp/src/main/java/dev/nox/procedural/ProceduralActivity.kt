package dev.nox.procedural

import android.app.Activity
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class ProceduralActivity : Activity() {
    private lateinit var spec: ScreenSpec
    private var selected: Int? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        spec = ProceduralGenerator.generate(intent.getIntExtra("seed", 1))
        selected = savedInstanceState?.getInt("selected", -1)?.takeIf { it in spec.entries.indices }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("selected", selected ?: -1)
        super.onSaveInstanceState(outState)
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(this).apply {
            addView(root)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        fun title(text: String) {
            root.addView(TextView(this).apply { id = R.id.heading; this.text = text; textSize = 24f })
        }
        val index = selected
        if (index == null) {
            title("Каталог")
            val ids = intArrayOf(R.id.entry_1, R.id.entry_2, R.id.entry_3, R.id.entry_4, R.id.entry_5)
            spec.entries.forEachIndexed { i, entry ->
                root.addView(Button(this).apply {
                    id = ids[i]; text = entry.label
                    setOnClickListener { selected = i; render() }
                })
            }
        } else {
            val entry = spec.entries[index]
            title(entry.label)
            root.addView(TextView(this).apply {
                id = R.id.detail_value
                text = "Код записи: ${entry.value}"
                textSize = 20f
            })
            root.addView(Button(this).apply {
                id = R.id.return_to_list; text = "Назад к каталогу"
                setOnClickListener { selected = null; render() }
            })
        }
        setContentView(scroll)
    }
}

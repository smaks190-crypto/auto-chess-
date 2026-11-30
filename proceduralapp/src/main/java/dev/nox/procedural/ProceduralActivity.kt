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
        val seed = intent.getIntExtra("seed", 1)
        if (intent.getStringExtra("mode") == "scroll") {
            renderScrollFixture(ScrollFixture.generate(seed))
            return
        }
        spec = ProceduralGenerator.generate(seed)
        selected = savedInstanceState?.getInt("selected", -1)?.takeIf { it in spec.entries.indices }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("selected", selected ?: -1)
        super.onSaveInstanceState(outState)
    }

    /** T2 fixture: no outer scrolling container, no target/answer marker. */
    private fun renderScrollFixture(fixture: ScrollFixture) {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left + dp(8), bars.top + dp(8), bars.right + dp(8), bars.bottom + dp(8))
                insets
            }
        }
        root.addView(TextView(this).apply {
            id = R.id.heading
            text = "Два независимых списка"
            textSize = 22f
        })
        val columns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(columns, LinearLayout.LayoutParams(-1, 0, 1f))
        fun column(title: String, containerId: Int, entries: List<String>) {
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            columns.addView(column, LinearLayout.LayoutParams(0, -1, 1f))
            column.addView(TextView(this).apply {
                text = title
                textSize = 18f
            })
            val scroll = ScrollView(this).apply {
                id = containerId
                isFillViewport = true
            }
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            entries.forEach { label ->
                list.addView(TextView(this).apply {
                    text = label
                    textSize = 20f
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(8), 0, dp(8), 0)
                }, LinearLayout.LayoutParams(-1, dp(64)))
            }
            scroll.addView(list)
            column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        column("Левый список", R.id.left_list, fixture.left)
        column("Правый список", R.id.right_list, fixture.right)
        setContentView(root)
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

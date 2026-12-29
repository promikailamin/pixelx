package demo

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

data class Item(val name: String, val count: Int = 0)

class MainActivity : Activity() {
    private val items = mutableListOf<Item>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        items += Item("a", 2)
        val view = TextView(this)
        view.text = items.sortedBy { it.count }.joinToString { "${it.name}:${it.count}" }
        view.setOnClickListener { Helper.greet(view.text.toString()) }
        setContentView(view)
    }
}

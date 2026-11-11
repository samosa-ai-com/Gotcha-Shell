package com.gotcha.shell

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

/** The app's only screen. Gotcha drives everything; this just says so. */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            TextView(this).apply {
                setText(R.string.managed_by_gotcha)
                gravity = Gravity.CENTER
                textSize = TEXT_SIZE_SP
            },
        )
    }

    private companion object {
        const val TEXT_SIZE_SP = 20f
    }
}

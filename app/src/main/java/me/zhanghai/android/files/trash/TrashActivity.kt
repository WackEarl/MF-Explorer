/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.os.Bundle
import android.view.View
import androidx.fragment.app.commit
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.getArgsOrNull
import me.zhanghai.android.files.util.putArgs

class TrashActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            val args = intent.extras?.getArgsOrNull<TrashFragment.Args>() ?: TrashFragment.Args(null, null)
            supportFragmentManager.commit {
                add(android.R.id.content, TrashFragment().putArgs(args))
            }
        }
    }
}

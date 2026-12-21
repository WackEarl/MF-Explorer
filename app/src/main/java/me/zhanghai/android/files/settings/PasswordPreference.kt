/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.Context
import android.text.method.PasswordTransformationMethod
import android.util.AttributeSet
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import com.takisoft.preferencex.EditTextPreference
import me.zhanghai.android.files.util.valueCompat
import androidx.preference.EditTextPreference as AndroidXEditTextPreference

class PasswordPreference : EditTextPreference {
    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(context: Context, attrs: AttributeSet?, @AttrRes defStyleAttr: Int) : super(
        context, attrs, defStyleAttr
    )

    constructor(
        context: Context,
        attrs: AttributeSet?,
        @AttrRes defStyleAttr: Int,
        @StyleRes defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes)

    init {
        // The password lives encrypted in Settings.FTP_SERVER_PASSWORD only; persisting the text
        // here would show the cipher text in the dialog and store typed text on top of it.
        isPersistent = false
        if (summaryProvider is AndroidXEditTextPreference.SimpleSummaryProvider) {
            summaryProvider = SimpleSummaryProvider
        }
    }

    override fun setText(text: String?) {
        // An empty input keeps the stored password. The preference itself never holds a password.
        if (!text.isNullOrEmpty()) {
            Settings.FTP_SERVER_PASSWORD.putValue(text)
        }
        super.setText(null)
    }

    object SimpleSummaryProvider : SummaryProvider<EditTextPreference> {
        override fun provideSummary(preference: EditTextPreference): CharSequence? {
            val password = Settings.FTP_SERVER_PASSWORD.valueCompat
            return if (password.isNotEmpty()) {
                PasswordTransformationMethod.getInstance().getTransformation(password, null)
            } else {
                AndroidXEditTextPreference.SimpleSummaryProvider.getInstance().provideSummary(
                    preference
                )
            }
        }
    }
}

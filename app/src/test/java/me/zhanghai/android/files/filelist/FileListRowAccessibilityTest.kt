/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.Dispatchers
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.text.Collator
import java.time.Instant

/**
 * Review #217 K-2: a screen reader hears nothing about the selection of a row, the long press has
 * no name, and the icon area is an extra node without a name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileListRowAccessibilityTest {
    private lateinit var themedContext: Context

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, app)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        themedContext = ContextThemeWrapper(app, R.style.Theme_MaterialFiles_Material3)
    }

    private fun stubListener(): FileListAdapter.Listener = Proxy.newProxyInstance(
        FileListAdapter.Listener::class.java.classLoader,
        arrayOf(FileListAdapter.Listener::class.java)
    ) { _, _, _ -> Unit } as FileListAdapter.Listener

    private val attributes = object : BasicFileAttributes {
        override fun lastModifiedTime(): FileTime = FileTime.from(Instant.ofEpochSecond(1_760_000_000L))
        override fun lastAccessTime(): FileTime = FileTime.fromMillis(0)
        override fun creationTime(): FileTime = FileTime.fromMillis(0)
        override fun isRegularFile(): Boolean = true
        override fun isDirectory(): Boolean = false
        override fun isSymbolicLink(): Boolean = false
        override fun isOther(): Boolean = false
        override fun size(): Long = 0L
        override fun fileKey(): Any? = null
    }

    // Made after setUp(): a path needs the installed file system providers.
    private val item: FileItem by lazy {
        val path = Paths.get("/tmp/mf-row-a11y/note.txt")
        FileItem(
            path = path,
            nameCollationKey = Collator.getInstance().getCollationKey(path.name),
            attributesNoFollowLinks = attributes,
            symbolicLinkTarget = null,
            symbolicLinkTargetAttributes = null,
            isHidden = false,
            mimeType = MimeType.TEXT_PLAIN
        )
    }

    private fun createAdapter(
        viewType: FileViewType,
        listener: FileListAdapter.Listener = stubListener()
    ): FileListAdapter =
        FileListAdapter(listener = listener, mainDispatcher = Dispatchers.Unconfined).also {
            it.viewType = viewType
            it.nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            it.replaceListAndIsSearching(listOf(item), isSearching = true, searchDirectory = null)
            shadowOf(Looper.getMainLooper()).idle()
        }

    private fun createHolder(adapter: FileListAdapter): FileListAdapter.ViewHolder =
        adapter.onCreateViewHolder(FrameLayout(themedContext), adapter.viewType.ordinal)

    private fun bind(adapter: FileListAdapter, holder: FileListAdapter.ViewHolder) {
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun stateOf(holder: FileListAdapter.ViewHolder): String? =
        ViewCompat.getStateDescription(holder.itemLayout)?.toString()

    @Test
    fun aSelectedRowAnnouncesThatItIsSelected() {
        for (viewType in FileViewType.values()) {
            val adapter = createAdapter(viewType)
            adapter.replaceSelectedFiles(fileItemSetOf(item))
            val holder = createHolder(adapter)
            bind(adapter, holder)

            assertEquals(
                viewType.name,
                themedContext.getString(R.string.file_list_item_selected), stateOf(holder)
            )
        }
    }

    @Test
    fun aRowThatIsNotSelectedAnnouncesNothing() {
        for (viewType in FileViewType.values()) {
            val adapter = createAdapter(viewType)
            val holder = createHolder(adapter)
            bind(adapter, holder)

            assertNull(viewType.name, stateOf(holder))
        }
    }

    @Test
    fun theAnnouncementFollowsASelectionChangeOfABoundRow() {
        val adapter = createAdapter(FileViewType.LIST)
        val holder = createHolder(adapter)
        bind(adapter, holder)

        // A change of the selection rebinds the row with a payload.
        adapter.replaceSelectedFiles(fileItemSetOf(item))
        adapter.onBindViewHolder(holder, 0, listOf(Any()))
        assertEquals(themedContext.getString(R.string.file_list_item_selected), stateOf(holder))

        adapter.replaceSelectedFiles(fileItemSetOf())
        adapter.onBindViewHolder(holder, 0, listOf(Any()))
        assertNull(stateOf(holder))
    }

    @Test
    fun theIconAreaIsNotAnExtraNodeForScreenReaders() {
        for (viewType in FileViewType.values()) {
            val adapter = createAdapter(viewType)
            val holder = createHolder(adapter)
            bind(adapter, holder)

            assertEquals(
                viewType.name,
                View.IMPORTANT_FOR_ACCESSIBILITY_NO, holder.iconLayout.importantForAccessibility
            )
        }
    }

    @Test
    fun theLongPressIsNamedSelect() {
        for (viewType in FileViewType.values()) {
            val adapter = createAdapter(viewType)
            val holder = createHolder(adapter)
            bind(adapter, holder)

            val info = holder.itemLayout.createAccessibilityNodeInfo()
            val action = info.actionList
                .firstOrNull { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK }
            assertNotNull("${viewType.name}: no long click action in ${info.actionList}", action)
            assertEquals(
                viewType.name,
                themedContext.getString(R.string.file_list_item_select_action), action!!.label?.toString()
            )
        }
    }

    @Test
    fun theLongPressStillSelectsTheRow() {
        val selections = mutableListOf<Boolean>()
        val listener = Proxy.newProxyInstance(
            FileListAdapter.Listener::class.java.classLoader,
            arrayOf(FileListAdapter.Listener::class.java)
        ) { _, method, args ->
            if (method.name == "selectFile") {
                selections += args[1] as Boolean
            }
            null
        } as FileListAdapter.Listener
        val adapter = createAdapter(FileViewType.LIST, listener)
        val holder = createHolder(adapter)
        bind(adapter, holder)

        holder.itemLayout.performLongClick()

        assertEquals(listOf(true), selections)
    }
}

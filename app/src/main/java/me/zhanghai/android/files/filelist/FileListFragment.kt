/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.TransactionTooLargeException
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.GravityCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.core.view.updatePaddingRelative
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.tabs.TabLayout
import com.leinardi.android.speeddial.SpeedDialView
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.compat.checkSelfPermissionCompat
import me.zhanghai.android.files.compat.setGroupDividerEnabledCompat
import me.zhanghai.android.files.databinding.FileListFragmentAppBarIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentBinding
import me.zhanghai.android.files.databinding.FileListFragmentBottomBarIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentContentIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentSpeedDialIncludeBinding
import me.zhanghai.android.files.databinding.FileListTabBinding
import me.zhanghai.android.files.batchrename.BatchRenameDialogFragment
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.extension
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.isApk
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.filejob.FileJobProgress
import me.zhanghai.android.files.filejob.FileJobProgressDialogFragment
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filelist.FileSortOptions.By
import me.zhanghai.android.files.filelist.FileSortOptions.Order
import me.zhanghai.android.files.fileproperties.FilePropertiesDialogFragment
import me.zhanghai.android.files.navigation.BookmarkDirectories
import me.zhanghai.android.files.navigation.BookmarkDirectory
import me.zhanghai.android.files.navigation.NavigationFragment
import me.zhanghai.android.files.navigation.NavigationRootMapLiveData
import me.zhanghai.android.files.provider.archive.createArchiveRootPath
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.terminal.Terminal
import me.zhanghai.android.files.trash.TrashLocations
import me.zhanghai.android.files.ui.AppBarLayoutExpandHackListener
import me.zhanghai.android.files.ui.CollapseActionViewOnBackPressedCallback
import me.zhanghai.android.files.ui.CoordinatorAppBarLayout
import me.zhanghai.android.files.ui.DrawerLayoutOnBackPressedCallback
import me.zhanghai.android.files.ui.FixQueryChangeSearchView
import me.zhanghai.android.files.ui.OverlayToolbarActionMode
import me.zhanghai.android.files.ui.PersistentBarLayout
import me.zhanghai.android.files.ui.PersistentBarLayoutToolbarActionMode
import me.zhanghai.android.files.ui.PersistentDrawerLayout
import me.zhanghai.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import me.zhanghai.android.files.ui.SpeedDialViewOnBackPressedCallback
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.ui.ToolbarActionMode
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import me.zhanghai.android.files.util.addOnBackPressedCallback
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.asFileName
import me.zhanghai.android.files.util.asFileNameOrNull
import me.zhanghai.android.files.util.checkSelfPermission
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.create
import me.zhanghai.android.files.util.createInstallPackageIntent
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.createManageAppAllFilesAccessPermissionIntent
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.fadeToVisibilityUnsafe
import me.zhanghai.android.files.util.getDimensionDp
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.hasSw600Dp
import me.zhanghai.android.files.util.isOrientationLandscape
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.setOnEditorConfirmActionListener
import me.zhanghai.android.files.util.setOwnImageViewerComponent
import me.zhanghai.android.files.util.setOwnVideoPlayerComponent
import me.zhanghai.android.files.viewer.audio.AudioSessionState
import me.zhanghai.android.files.viewer.audio.AudioPlayerActivity
import me.zhanghai.android.files.viewer.audio.AudioPlayRequest
import me.zhanghai.android.files.viewer.audio.AudioFileListQueue
import me.zhanghai.android.files.file.isAudio
import me.zhanghai.android.files.util.INTERNAL_AUDIO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.chooserWithOwnAudioPlayer
import me.zhanghai.android.files.util.setOwnAudioPlayerComponent
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.util.INTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.chooserWithOwnVideoPlayer
import me.zhanghai.android.files.util.setOwnPdfViewerComponent
import me.zhanghai.android.files.file.isPdf
import me.zhanghai.android.files.util.INTERNAL_PDF_VIEWER_CLASS_NAME
import me.zhanghai.android.files.util.chooserWithOwnPdfViewer
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.util.getParcelableSafe
import me.zhanghai.android.files.util.takeIfNotEmpty
import me.zhanghai.android.files.util.toUserMessage
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.viewModels
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.image.ImageViewerActivity

class FileListFragment : Fragment(), BreadcrumbLayout.Listener, FileListAdapter.Listener,
    ConfirmReplaceFileDialogFragment.Listener, OpenApkDialogFragment.Listener,
    ConfirmDeleteFilesDialogFragment.Listener, CreateArchiveDialogFragment.Listener,
    RenameFileDialogFragment.Listener, CreateFileDialogFragment.Listener,
    BatchRenameDialogFragment.Listener,
    CreateDirectoryDialogFragment.Listener, NavigateToPathDialogFragment.Listener,
    NavigationFragment.Listener, ShowRequestAllFilesAccessRationaleDialogFragment.Listener,
    ShowRequestNotificationPermissionRationaleDialogFragment.Listener,
    ShowRequestNotificationPermissionInSettingsRationaleDialogFragment.Listener,
    ShowRequestStoragePermissionRationaleDialogFragment.Listener,
    ShowRequestStoragePermissionInSettingsRationaleDialogFragment.Listener {
    private val requestAllFilesAccessLauncher = registerForActivityResult(
        RequestAllFilesAccessContract(), this::onRequestAllFilesAccessResult
    )
    private val requestStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(), this::onRequestStoragePermissionResult
    )
    private val requestStoragePermissionInSettingsLauncher = registerForActivityResult(
        RequestPermissionInSettingsContract(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
        this::onRequestStoragePermissionInSettingsResult
    )
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(), this::onRequestNotificationPermissionResult
    )
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val requestNotificationPermissionInSettingsLauncher = registerForActivityResult(
        RequestPermissionInSettingsContract(android.Manifest.permission.POST_NOTIFICATIONS),
        this::onRequestNotificationPermissionInSettingsResult
    )

    private val args by args<Args>()
    private val argsPath by lazy { args.intent.extraPath }

    private val viewModel by viewModels { { FileListViewModel() } }

    private lateinit var binding: Binding

    private var pendingRevealPath: Path? = null

    private lateinit var navigationFragment: NavigationFragment

    private lateinit var menuBinding: MenuBinding

    private lateinit var overlayActionMode: ToolbarActionMode

    private lateinit var bottomActionMode: ToolbarActionMode

    private lateinit var layoutManager: GridLayoutManager

    private lateinit var adapter: FileListAdapter

    private var applyingTab = false

    private var updatingTabs = false

    private var fileJobsVisible = false

    private lateinit var searchViewOnBackPressedCallback: CollapseActionViewOnBackPressedCallback

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        Binding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        FileJobProgress.snapshots.observe(viewLifecycleOwner) {
            val visible = FileJobProgress.current().isNotEmpty()
            if (visible != fileJobsVisible) {
                fileJobsVisible = visible
                activity?.invalidateOptionsMenu()
            }
        }

        if (savedInstanceState == null) {
            navigationFragment = NavigationFragment()
            childFragmentManager.commit { add(R.id.navigationFragment, navigationFragment) }
        } else {
            navigationFragment = childFragmentManager.findFragmentById(R.id.navigationFragment)
                as NavigationFragment
        }
        navigationFragment.listener = this
        val activity = requireActivity() as AppCompatActivity
        activity.setTitle(R.string.file_list_title)
        activity.setSupportActionBar(binding.toolbar)
        binding.toolbar.setOnClickListener {
            if (shouldShowCollapsedSearchSubtitle()) {
                expandCollapsedSearch()
            }
        }
        overlayActionMode = OverlayToolbarActionMode(binding.overlayToolbar, binding.toolbar)
        bottomActionMode = PersistentBarLayoutToolbarActionMode(
            binding.persistentBarLayout, binding.bottomBarLayout, binding.bottomToolbar
        )
        val contentLayoutInitialPaddingBottom = binding.contentLayout.paddingBottom
        binding.appBarLayout.addOnOffsetChangedListener { _, verticalOffset ->
            binding.contentLayout.updatePaddingRelative(
                bottom = contentLayoutInitialPaddingBottom +
                    binding.appBarLayout.totalScrollRange + verticalOffset
            )
        }
        binding.appBarLayout.syncBackgroundColorTo(binding.overlayToolbar)
        binding.breadcrumbLayout.setListener(this)
        binding.addTabButton.setOnClickListener { openNewTab(currentPath) }
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (updatingTabs) {
                    return
                }
                val id = tab.tag as? Long ?: return
                if (id == viewModel.activeTabId) {
                    return
                }
                OpenTabsPersistence.app.onUserTabChange()
                viewModel.selectTab(id, layoutManager.onSaveInstanceState())
                syncSearchView()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}

            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        if (!(activity.hasSw600Dp && activity.isOrientationLandscape)) {
            binding.swipeRefreshLayout.setProgressViewEndTarget(
                true, binding.swipeRefreshLayout.progressViewEndOffset
            )
        }
        binding.swipeRefreshLayout.setOnRefreshListener { this.refresh() }
        layoutManager = GridLayoutManager(activity, 1)
        binding.recyclerView.layoutManager = layoutManager
        adapter = FileListAdapter(this, previewScope = viewLifecycleOwner.lifecycleScope)
        binding.recyclerView.adapter = adapter
        // Sorting finishes after the listing was handed to the adapter, so a folder created with
        // "New folder" can only be revealed once the sorted list is applied.
        adapter.onListApplied = { revealPendingPath() }
        // A change animation swaps the row for a new view, which cancels a touch on the old one.
        // Rows are rebound when their content changes, so they keep their view instead.
        (binding.recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        // Thumbnails that failed while the share was unreachable load again once it may be back.
        viewLifecycleOwner.lifecycle.addObserver(
            NetworkAvailableObserver(activity.applicationContext) {
                adapter.retryFailedThumbnails()
            }
        )
        val fastScroller = ThemedFastScroller.create(binding.recyclerView)
        binding.recyclerView.setOnApplyWindowInsetsListener(
            ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView, fastScroller)
        )
        binding.speedDialView.inflate(R.menu.file_list_speed_dial)
        binding.speedDialView.setOnActionSelectedListener {
            when (it.id) {
                R.id.action_create_file -> showCreateFileDialog()
                R.id.action_create_directory -> showCreateDirectoryDialog()
            }
            // Returning false causes the speed dial to close without animation.
            //return false
            binding.speedDialView.close()
            true
        }

        val viewLifecycleOwner = viewLifecycleOwner
        val upCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (viewModel.canNavigateUpBreadcrumb) {
                    viewModel.navigateUp()
                } else {
                    OpenTabsPersistence.app.onUserTabChange()
                    viewModel.closeTab(viewModel.activeTabId)
                    syncSearchView()
                }
            }
        }
        addOnBackPressedCallback(upCallback)
        addOnBackPressedCallback(overlayActionMode.onBackPressedCallback)
        addOnBackPressedCallback(SpeedDialViewOnBackPressedCallback(binding.speedDialView))
        binding.drawerLayout?.let {
            addOnBackPressedCallback(DrawerLayoutOnBackPressedCallback(it))
        }
        // Added last so that it still comes first, like the toolbar's own callback it replaces.
        searchViewOnBackPressedCallback = CollapseActionViewOnBackPressedCallback(
            binding.toolbar,
            requireActivity().onBackPressedDispatcher,
            hasActiveQuery = { hasActiveSearchQuery() },
            clearQuery = { clearSearchQuery() }
        )
        addOnBackPressedCallback(searchViewOnBackPressedCallback)

        if (!viewModel.hasTrail) {
            var path = argsPath
            val intent = args.intent
            var pickOptions: PickOptions? = null
            when (val action = intent.action) {
                Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT,
                Intent.ACTION_CREATE_DOCUMENT -> {
                    val mode = if (action == Intent.ACTION_CREATE_DOCUMENT) {
                        PickOptions.Mode.CREATE_FILE
                    } else {
                        PickOptions.Mode.OPEN_FILE
                    }
                    val mimeType = intent.type?.asMimeTypeOrNull() ?: MimeType.ANY
                    val fileName = if (mode == PickOptions.Mode.CREATE_FILE) {
                        intent.getStringExtra(Intent.EXTRA_TITLE)?.asFileNameOrNull()?.value
                            ?: mimeType.extension?.let { "file.$it" } ?: "file"
                    } else {
                        null
                    }
                    val readOnly = action == Intent.ACTION_GET_CONTENT
                    val extraMimeTypes = if (mode == PickOptions.Mode.OPEN_FILE) {
                        intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)
                            ?.mapNotNull { it.asMimeTypeOrNull() }?.takeIfNotEmpty()
                    } else {
                        null
                    }
                    val mimeTypes = extraMimeTypes ?: listOf(mimeType)
                    val localOnly = intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false)
                    val allowMultiple = mode != PickOptions.Mode.CREATE_FILE &&
                        intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
                    pickOptions =
                        PickOptions(mode, fileName, readOnly, mimeTypes, localOnly, allowMultiple)
                }
                Intent.ACTION_OPEN_DOCUMENT_TREE -> {
                    val localOnly = intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false)
                    pickOptions = PickOptions(
                        PickOptions.Mode.OPEN_DIRECTORY, null, false, emptyList(), localOnly, false
                    )
                }
                ACTION_VIEW_DOWNLOADS ->
                    path = Paths.get(
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS
                        ).path
                    )
                else ->
                    if (path != null) {
                        val mimeType = intent.type?.asMimeTypeOrNull()
                        if (mimeType != null && path.isArchiveFile(mimeType)) {
                            path = path.createArchiveRootPath()
                        }
                    }
            }
            if (path == null) {
                path = Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat
            }
            val stateTabs = savedInstanceState
                ?.getParcelableSafe<OpenTabs>(STATE_OPEN_TABS)
                ?.takeIf { it.paths.isNotEmpty() }
            if (pickOptions != null) {
                viewModel.resetTo(path)
                viewModel.pickOptions = pickOptions
                OpenTabsLog.log("restore source=picker, saved tabs not used")
            } else if (stateTabs != null) {
                // The activity is recreated, e.g. after the system destroyed it while another
                // activity like the image viewer was in front: the tabs come back from the
                // saved instance state, whether or not the setting restores them on a new start.
                viewModel.restoreTabs(stateTabs.paths, stateTabs.selectedIndex)
                OpenTabsLog.log(
                    "restore source=saved_state tabs=${stateTabs.paths.size} " +
                        "selected=${stateTabs.selectedIndex}"
                )
            } else {
                val saved = OpenTabsPersistence.app.readSaved()
                val explicitPath = path.takeIf { argsPath != null || intent.action == ACTION_VIEW_DOWNLOADS }
                if (saved is SavedTabs.Found) {
                    viewModel.restoreTabs(saved.tabs.paths, saved.tabs.selectedIndex)
                    OpenTabsLog.log(
                        "restore source=prefs tabs=${saved.tabs.paths.size} " +
                            "selected=${saved.tabs.selectedIndex} explicitPath=${explicitPath != null}"
                    )
                    if (explicitPath != null) {
                        viewModel.focusPath(explicitPath)
                    }
                } else {
                    viewModel.resetTo(path)
                    OpenTabsPersistence.app.onFallback(saved as SavedTabs.None)
                }
            }
        } else {
            OpenTabsLog.log(
                "restore source=viewmodel tabs=${viewModel.tabsLiveData.value?.ids?.size ?: 0}"
            )
        }
        OpenTabsPersistence.app.markRestoreDone()
        OpenTabsLog.log("restore done savedInstanceState=${savedInstanceState != null}")
        viewModel.currentPathLiveData.observe(viewLifecycleOwner) { onCurrentPathChanged(it) }
        viewModel.searchViewExpandedLiveData.observe(viewLifecycleOwner) {
            onSearchViewExpandedChanged()
        }
        viewModel.breadcrumbLiveData.observe(viewLifecycleOwner) {
            upCallback.isEnabled = viewModel.canNavigateUpBreadcrumb || viewModel.canCloseTab
            binding.breadcrumbLayout.setData(it)
        }
        viewModel.tabsLiveData.observe(viewLifecycleOwner) {
            upCallback.isEnabled = viewModel.canNavigateUpBreadcrumb || viewModel.canCloseTab
            onTabsChanged(it)
            saveOpenTabs(it)
        }
        Settings.BOOKMARK_DIRECTORIES.observe(viewLifecycleOwner) {
            viewModel.tabsLiveData.value?.let { onTabsChanged(it) }
        }
        viewModel.viewTypeLiveData.observe(viewLifecycleOwner) { onViewTypeChanged(it) }
        // Live data only calls observeForever() on its sources when it is active, so we have to
        // make view type live data active first (so that it can load its initial value) before we
        // register another observer that needs to get the view type.
        if (binding.persistentDrawerLayout != null) {
            Settings.FILE_LIST_PERSISTENT_DRAWER_OPEN.observe(viewLifecycleOwner) {
                onPersistentDrawerOpenChanged(it)
            }
        }
        viewModel.sortOptionsLiveData.observe(viewLifecycleOwner) { onSortOptionsChanged(it) }
        viewModel.viewSortPathSpecificLiveData.observe(viewLifecycleOwner) {
            onViewSortPathSpecificChanged(it)
        }
        viewModel.pickOptionsLiveData.observe(viewLifecycleOwner) { onPickOptionsChanged(it) }
        viewModel.selectedFilesLiveData.observe(viewLifecycleOwner) { onSelectedFilesChanged(it) }
        viewModel.pasteStateLiveData.observe(viewLifecycleOwner) { onPasteStateChanged(it) }
        Settings.FILE_NAME_ELLIPSIZE.observe(viewLifecycleOwner) { onFileNameEllipsizeChanged(it) }
        Settings.SHOW_FOLDER_PREVIEW.observe(viewLifecycleOwner) {
            onShowFolderPreviewChanged(it)
        }
        Settings.READ_REMOTE_FILES_FOR_THUMBNAIL.observe(viewLifecycleOwner) {
            adapter.refreshFolderPreviews()
        }
        // File jobs and the local watch service invalidate the shared cache off the main thread
        // without changing the FileItems the list shows, so rebind the folder tiles explicitly.
        viewLifecycleOwner.lifecycleScope.launch {
            FolderPreviewLoader.sharedCache.invalidations.drop(1).collect {
                adapter.refreshFolderPreviews()
            }
        }
        viewModel.fileListLiveData.observe(viewLifecycleOwner) { onFileListChanged(it) }
        viewModel.createFileTargetLiveData.observe(viewLifecycleOwner) {
            onCreateFileTargetChecked()
        }
        Settings.FILE_LIST_SHOW_HIDDEN_FILES.observe(viewLifecycleOwner) {
            onShowHiddenFilesChanged(it)
        }
        // The "Now playing" action of the toolbar follows the player, which lives in its service.
        AudioSessionState.active.observe(viewLifecycleOwner) {
            activity?.invalidateOptionsMenu()
        }
    }

    override fun onResume() {
        super.onResume()

        adapter.retryFailedThumbnails()

        if (!viewModel.isNotificationPermissionRequested) {
            ensureStorageAccess()
        }
        if (!viewModel.isStorageAccessRequested) {
            ensureNotificationPermission()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        // Only the paths and the selected index, at most as many as can be open, so the state
        // stays small. Nothing of it is written to the settings.
        val tabs = viewModel.tabsLiveData.value
        if (viewModel.pickOptions == null && tabs != null && tabs.paths.isNotEmpty()) {
            outState.putParcelable(
                STATE_OPEN_TABS,
                OpenTabs(tabs.paths.take(FileListViewModel.MAX_TABS), tabs.selectedIndex)
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        // A finished picker must not make the app forget the tabs of the main file list.
        if (requireActivity().isFinishing && viewModel.pickOptions == null) {
            OpenTabsPersistence.app.forget()
        }
    }

    override fun onDestroyView() {
        binding.recyclerView.adapter = null
        super.onDestroyView()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        menuBinding = MenuBinding.inflate(menu, inflater)
        menuBinding.viewSortItem.subMenu!!.setGroupDividerEnabledCompat(true)
        setUpSearchView()
    }

    private fun setUpSearchView() {
        val searchView = menuBinding.searchItem.actionView as FixQueryChangeSearchView
        // MenuItem.OnActionExpandListener.onMenuItemActionExpand() is called before SearchView
        // resets the query.
        searchView.setOnSearchClickListener {
            if (applyingTab) {
                return@setOnSearchClickListener
            }
            viewModel.isSearchViewExpanded = true
            searchView.setQuery(viewModel.searchViewQuery, false)
            updateAdapterFileList()
        }
        // SearchView.OnCloseListener.onClose() is not always called.
        menuBinding.searchItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                if (!applyingTab) {
                    viewModel.isSearchViewExpanded = true
                }
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                if (!applyingTab) {
                    viewModel.isSearchViewExpanded = false
                    updateSearchBackCallback()
                    updateAdapterFileList()
                }
                return true
            }
        })
        val queryText = searchView.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)
        queryText.setOnEditorActionListener { _, actionId, event ->
            val enterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER
            val submitAction = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_SEND
            if (enterKey || submitAction) {
                submitDeepSearch(queryText.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        queryText.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP &&
                event.hasNoModifiers()) {
                submitDeepSearch(queryText.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                submitDeepSearch(query)
                return true
            }

            override fun onQueryTextChange(query: String): Boolean {
                if (applyingTab || searchView.shouldIgnoreQueryChange) {
                    return false
                }
                viewModel.searchViewQuery = query
                if (viewModel.searchState.isSearching && query != viewModel.searchState.query) {
                    viewModel.stopSearching()
                }
                updateSearchBackCallback()
                updateAdapterFileList()
                return false
            }
        })
        if (viewModel.isSearchViewExpanded) {
            menuBinding.searchItem.expandActionView()
        }
    }

    private fun submitDeepSearch(query: String) {
        if (applyingTab || query.isEmpty()) {
            return
        }
        viewModel.isSearchViewExpanded = true
        viewModel.search(query)
        binding.toolbar.setSubtitle(R.string.loading)
        binding.swipeRefreshLayout.isRefreshing = true
        binding.searchProgress.fadeToVisibilityUnsafe(true, gone = true)
    }

    private fun collapseSearchView() {
        if (this::menuBinding.isInitialized && menuBinding.searchItem.isActionViewExpanded) {
            menuBinding.searchItem.collapseActionView()
        }
    }

    private fun hasActiveSearchQuery(): Boolean =
        viewModel.searchViewQuery.isNotEmpty() || viewModel.searchState.isSearching

    private fun activeSearchQuery(): String =
        CollapsedSearchSubtitle.query(
            viewModel.searchViewQuery,
            viewModel.searchState.query,
            viewModel.searchState.isSearching
        )

    private fun shouldShowCollapsedSearchSubtitle(): Boolean =
        CollapsedSearchSubtitle.shouldShow(viewModel.isSearchViewExpanded, activeSearchQuery())

    private fun expandCollapsedSearch() {
        if (this::menuBinding.isInitialized && !menuBinding.searchItem.isActionViewExpanded) {
            menuBinding.searchItem.expandActionView()
        }
    }

    private fun applyToolbarSubtitle(stateful: Stateful<List<FileItem>>, displayed: List<FileItem>?) {
        val isSearching = viewModel.searchState.isSearching
        val showSearch = shouldShowCollapsedSearchSubtitle()
        binding.toolbar.isClickable = showSearch
        when {
            stateful is Failure -> binding.toolbar.setSubtitle(R.string.error)
            isSearching && stateful !is Success -> binding.toolbar.setSubtitle(R.string.loading)
            stateful is Loading -> binding.toolbar.setSubtitle(R.string.loading)
            showSearch ->
                binding.toolbar.subtitle =
                    getString(R.string.file_list_search_query_subtitle, activeSearchQuery())
            displayed != null -> binding.toolbar.subtitle = getSubtitle(displayed)
        }
    }

    private fun updateToolbarSubtitle() {
        val stateful = viewModel.fileListLiveData.value ?: return
        applyToolbarSubtitle(stateful, stateful.value?.let { displayedFiles(it) })
    }

    private fun updateSearchBackCallback() {
        if (!this::searchViewOnBackPressedCallback.isInitialized) {
            return
        }
        searchViewOnBackPressedCallback.isEnabled =
            viewModel.isSearchViewExpanded || hasActiveSearchQuery()
    }

    private fun clearSearchQuery() {
        viewModel.searchViewQuery = ""
        viewModel.stopSearching()
        if (this::menuBinding.isInitialized && menuBinding.searchItem.isActionViewExpanded) {
            val searchView = menuBinding.searchItem.actionView as FixQueryChangeSearchView
            searchView.setQuery("", false)
        }
        updateSearchBackCallback()
        updateAdapterFileList()
    }

    private fun closeSearch() {
        clearSearchQuery()
        collapseSearchView()
        if (viewModel.isSearchViewExpanded) {
            viewModel.isSearchViewExpanded = false
        }
        updateSearchBackCallback()
    }

    private fun syncSearchView() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        applyingTab = true
        try {
            val item = menuBinding.searchItem
            if (viewModel.isSearchViewExpanded) {
                if (!item.isActionViewExpanded) {
                    item.expandActionView()
                }
                val searchView = item.actionView as FixQueryChangeSearchView
                searchView.setQuery(viewModel.searchViewQuery, false)
            } else if (item.isActionViewExpanded) {
                item.collapseActionView()
            }
        } finally {
            applyingTab = false
        }
        updateSearchBackCallback()
        updateToolbarSubtitle()
    }

    private fun saveOpenTabs(tabs: FileTabs) {
        OpenTabsPersistence.app.save(
            tabs.paths, tabs.selectedIndex, viewModel.pickOptions != null
        )
    }

    private fun onTabsChanged(tabs: FileTabs) {
        val tabLayout = binding.tabLayout
        val sameIds = tabLayout.tabCount == tabs.ids.size &&
            tabs.ids.indices.all { tabLayout.getTabAt(it)?.tag == tabs.ids[it] }
        updatingTabs = true
        try {
            if (!sameIds) {
                tabLayout.removeAllTabs()
                val showClose = tabs.ids.size > 1
                for (index in tabs.ids.indices) {
                    val id = tabs.ids[index]
                    val tab = tabLayout.newTab()
                    tab.tag = id
                    tab.customView = createTabView(id, tabTitle(tabs.paths[index]), showClose)
                    // A long-clickable custom view would swallow the taps that select the tab,
                    // so listen on the tab view itself.
                    tab.view.setOnLongClickListener {
                        viewModel.tabPath(id)?.let { addBookmark(it) }
                        true
                    }
                    tabLayout.addTab(tab, index == tabs.selectedIndex)
                }
                // The rebuilt bar starts scrolled to the start; bring the selected tab, e.g. the
                // one "+" just opened, into view once the new tabs are laid out. A post could
                // run before that layout pass and find the new tab with width 0.
                val selectedIndex = tabs.selectedIndex
                tabLayout.doOnPreDraw { tabLayout.scrollTabIntoView(selectedIndex) }
            } else {
                val showClose = tabs.ids.size > 1
                for (index in tabs.ids.indices) {
                    val view = tabLayout.getTabAt(index)?.customView ?: continue
                    val tabBinding = FileListTabBinding.bind(view)
                    tabBinding.titleText.text = tabTitle(tabs.paths[index])
                    tabBinding.closeButton.isVisible = showClose
                }
                if (tabLayout.selectedTabPosition != tabs.selectedIndex) {
                    tabLayout.getTabAt(tabs.selectedIndex)?.select()
                }
            }
        } finally {
            updatingTabs = false
        }
        updateTabBarVisibility()
    }

    private fun updateTabBarVisibility() {
        binding.tabBarLayout.isVisible = viewModel.pickOptions == null
    }

    private fun createTabView(id: Long, title: String, showClose: Boolean): View {
        val tabBinding = FileListTabBinding.inflate(layoutInflater, binding.tabLayout, false)
        tabBinding.titleText.text = title
        tabBinding.closeButton.isVisible = showClose
        tabBinding.closeButton.setOnClickListener {
            OpenTabsPersistence.app.onUserTabChange()
            if (viewModel.closeTab(id)) {
                syncSearchView()
            }
        }
        return tabBinding.root
    }

    private fun tabTitle(path: Path): String {
        Settings.BOOKMARK_DIRECTORIES.valueCompat
            .firstOrNull { it.path == path }
            ?.customName
            ?.takeIfNotEmpty()
            ?.let { return it }
        val root = NavigationRootMapLiveData.value?.get(path)
        return root?.getName(requireContext()) ?: path.name
    }

    private fun openNewTab(path: Path) {
        if (viewModel.pickOptions != null) {
            return
        }
        OpenTabsPersistence.app.onUserTabChange()
        if (!viewModel.openTab(path, layoutManager.onSaveInstanceState())) {
            showToast(R.string.file_list_tabs_full)
        } else {
            syncSearchView()
        }
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateViewSortMenuItems()
        updateSelectAllMenuItem()
        updateShowHiddenFilesMenuItem()
        updateNewTabMenuItem()
        menuBinding.fileJobsItem.isVisible = FileJobProgress.current().isNotEmpty()
        menuBinding.nowPlayingItem.isVisible = AudioSessionState.isActive
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                binding.drawerLayout?.openDrawer(GravityCompat.START)
                if (binding.persistentDrawerLayout != null) {
                    Settings.FILE_LIST_PERSISTENT_DRAWER_OPEN.putValue(
                        !Settings.FILE_LIST_PERSISTENT_DRAWER_OPEN.valueCompat
                    )
                }
                true
            }
            R.id.action_file_jobs -> {
                FileJobProgressDialogFragment.show(this)
                true
            }
            R.id.action_now_playing -> {
                startActivitySafe(Intent(requireContext(), AudioPlayerActivity::class.java))
                true
            }
            R.id.action_view_list -> {
                viewModel.viewType = FileViewType.LIST
                true
            }
            R.id.action_view_grid -> {
                viewModel.viewType = FileViewType.GRID
                true
            }
            R.id.action_sort_by_name -> {
                viewModel.setSortBy(By.NAME)
                true
            }
            R.id.action_sort_by_type -> {
                viewModel.setSortBy(By.TYPE)
                true
            }
            R.id.action_sort_by_size -> {
                viewModel.setSortBy(By.SIZE)
                true
            }
            R.id.action_sort_by_last_modified -> {
                viewModel.setSortBy(By.LAST_MODIFIED)
                true
            }
            R.id.action_sort_order_ascending -> {
                viewModel.setSortOrder(
                    if (!menuBinding.sortOrderAscendingItem.isChecked) {
                        Order.ASCENDING
                    } else {
                        Order.DESCENDING
                    }
                )
                true
            }
            R.id.action_sort_directories_first -> {
                viewModel.setSortDirectoriesFirst(!menuBinding.sortDirectoriesFirstItem.isChecked)
                true
            }
            R.id.action_reset_folder_view_sort -> {
                viewModel.isViewSortPathSpecific = false
                true
            }
            R.id.action_use_view_sort_as_default -> {
                viewModel.useCurrentViewSortAsDefault()
                true
            }
            R.id.action_new_task -> {
                openNewTab(currentPath)
                true
            }
            R.id.action_navigate_up -> {
                navigateUp()
                true
            }
            R.id.action_navigate_to -> {
                showNavigateToPathDialog()
                true
            }
            R.id.action_refresh -> {
                refresh()
                true
            }
            R.id.action_select_all -> {
                selectAllFiles()
                true
            }
            R.id.action_show_hidden_files -> {
                setShowHiddenFiles(!menuBinding.showHiddenFilesItem.isChecked)
                true
            }
            R.id.action_share -> {
                share()
                true
            }
            R.id.action_copy_path -> {
                copyPath()
                true
            }
            R.id.action_open_in_terminal -> {
                openInTerminal()
                true
            }
            R.id.action_add_bookmark -> {
                addBookmark()
                true
            }
            R.id.action_create_shortcut -> {
                createShortcut()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (bottomActionMode.isActive) {
            val menu = bottomActionMode.menu
            menu.setQwertyMode(
                KeyCharacterMap.load(event.deviceId).keyboardType != KeyCharacterMap.NUMERIC
            )
            if (menu.performShortcut(keyCode, event, 0)) {
                return true
            }
        }
        if (overlayActionMode.isActive) {
            val menu = overlayActionMode.menu
            menu.setQwertyMode(
                KeyCharacterMap.load(event.deviceId).keyboardType != KeyCharacterMap.NUMERIC
            )
            if (menu.performShortcut(keyCode, event, 0)) {
                return true
            }
        }
        return false
    }

    private fun onPersistentDrawerOpenChanged(open: Boolean) {
        binding.persistentDrawerLayout?.let {
            if (open) {
                it.openDrawer(GravityCompat.START)
            } else {
                it.closeDrawer(GravityCompat.START)
            }
        }
        updateSpanCount()
    }

    private fun onCurrentPathChanged(path: Path) {
        updateOverlayToolbar()
        updateBottomToolbar()
    }

    private fun onSearchViewExpandedChanged() {
        updateSearchBackCallback()
        updateViewSortMenuItems()
        updateToolbarSubtitle()
    }

    private fun onFileListChanged(stateful: Stateful<List<FileItem>>) {
        val files = stateful.value
        val isSearching = viewModel.searchState.isSearching
        val displayed = files?.let { displayedFiles(it) }
        applyToolbarSubtitle(stateful, displayed)
        val hasFiles = !files.isNullOrEmpty()
        val searchRunning = isSearching && stateful !is Success && stateful !is Failure
        binding.searchProgress.fadeToVisibilityUnsafe(searchRunning, gone = true)
        binding.swipeRefreshLayout.isRefreshing = (stateful is Loading && hasFiles && !isSearching) ||
            (searchRunning && !hasFiles)
        binding.progress.fadeToVisibilityUnsafe(stateful is Loading && !hasFiles && !isSearching)
        binding.errorText.fadeToVisibilityUnsafe(stateful is Failure && !hasFiles)
        if (stateful is Failure && !hasFiles) {
            binding.errorText.bringToFront()
        }
        val throwable = (stateful as? Failure)?.throwable
        if (throwable != null) {
            val error = throwable.toUserMessage()
            if (hasFiles) {
                showToast(error)
            } else {
                binding.errorText.text = error
            }
        }
        binding.emptyView.fadeToVisibilityUnsafe(stateful is Success && displayed.isNullOrEmpty())
        if (displayed != null) {
            adapter.replaceListAndIsSearching(displayed, isSearching, searchDirectory())
        } else if (!isSearching) {
            // This resets animation as well.
            adapter.clear()
        }
        if (stateful is Success) {
            viewModel.pendingState?.let { layoutManager.onRestoreInstanceState(it) }
            revealPendingPath()
        }
    }

    // Brings a folder created with "New folder" into view once the listing contains it, instead
    // of leaving it above the visible area.
    private fun revealPendingPath() {
        val path = pendingRevealPath ?: return
        if (path.parent != currentPath || viewModel.searchState.isSearching) {
            pendingRevealPath = null
            return
        }
        val position = adapter.positionOf(path)
        if (position == RecyclerView.NO_POSITION) {
            return
        }
        pendingRevealPath = null
        binding.recyclerView.scrollToPosition(position)
    }

    private fun getSubtitle(files: List<FileItem>): String {
        val directoryCount = files.count { it.attributes.isDirectory }
        val fileCount = files.size - directoryCount
        val directoryCountText = if (directoryCount > 0) {
            getQuantityString(
                R.plurals.file_list_subtitle_directory_count_format, directoryCount, directoryCount
            )
        } else {
            null
        }
        val fileCountText = if (fileCount > 0) {
            getQuantityString(
                R.plurals.file_list_subtitle_file_count_format, fileCount, fileCount
            )
        } else {
            null
        }
        return when {
            !directoryCountText.isNullOrEmpty() && !fileCountText.isNullOrEmpty() ->
                (directoryCountText + getString(R.string.file_list_subtitle_separator)
                    + fileCountText)
            !directoryCountText.isNullOrEmpty() -> directoryCountText
            !fileCountText.isNullOrEmpty() -> fileCountText
            else -> getString(R.string.empty)
        }
    }

    private fun onViewTypeChanged(viewType: FileViewType) {
        updateSpanCount()
        adapter.viewType = viewType
        updateViewSortMenuItems()
    }

    private fun updateSpanCount() {
        layoutManager.spanCount = when (viewModel.viewType) {
            FileViewType.LIST -> 1
            FileViewType.GRID -> {
                var widthDp = resources.configuration.screenWidthDp
                val persistentDrawerLayout = binding.persistentDrawerLayout
                if (persistentDrawerLayout != null &&
                    persistentDrawerLayout.isDrawerOpen(GravityCompat.START)) {
                    widthDp -= getDimensionDp(R.dimen.navigation_max_width).roundToInt()
                }
                (widthDp / 180).coerceAtLeast(2)
            }
        }
    }

    private fun onSortOptionsChanged(sortOptions: FileSortOptions) {
        adapter.sortOptions = sortOptions
        updateViewSortMenuItems()
    }

    private fun onViewSortPathSpecificChanged(pathSpecific: Boolean) {
        updateViewSortMenuItems()
    }

    private fun updateViewSortMenuItems() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val searchViewExpanded = viewModel.isSearchViewExpanded
        menuBinding.viewSortItem.isVisible = !searchViewExpanded
        if (searchViewExpanded) {
            return
        }
        val viewType = viewModel.viewType
        val checkedViewTypeItem = when (viewType) {
            FileViewType.LIST -> menuBinding.viewListItem
            FileViewType.GRID -> menuBinding.viewGridItem
        }
        checkedViewTypeItem.isChecked = true
        val sortOptions = viewModel.sortOptions
        val checkedSortByItem = when (sortOptions.by) {
            By.NAME -> menuBinding.sortByNameItem
            By.TYPE -> menuBinding.sortByTypeItem
            By.SIZE -> menuBinding.sortBySizeItem
            By.LAST_MODIFIED -> menuBinding.sortByLastModifiedItem
        }
        checkedSortByItem.isChecked = true
        menuBinding.sortOrderAscendingItem.isChecked = sortOptions.order == Order.ASCENDING
        menuBinding.sortDirectoriesFirstItem.isChecked = sortOptions.isDirectoriesFirst
        menuBinding.resetFolderViewSortItem.isVisible = viewModel.isViewSortPathSpecific
    }

    private fun navigateUp() {
        closeSearch()
        viewModel.navigateUp()
    }

    private fun showNavigateToPathDialog() {
        NavigateToPathDialogFragment.show(currentPath, this)
    }

    private fun refresh() {
        adapter.reloadFolderPreviews(currentPath)
        viewModel.reload()
    }

    private fun setShowHiddenFiles(showHiddenFiles: Boolean) {
        Settings.FILE_LIST_SHOW_HIDDEN_FILES.putValue(showHiddenFiles)
    }

    private fun onShowHiddenFilesChanged(showHiddenFiles: Boolean) {
        updateAdapterFileList()
        adapter.refreshFolderPreviews()
        updateShowHiddenFilesMenuItem()
    }

    private fun updateAdapterFileList() {
        val stateful = viewModel.fileListLiveData.value ?: return
        val files = stateful.value ?: return
        val displayed = displayedFiles(files)
        val isSearching = viewModel.searchState.isSearching
        adapter.replaceListAndIsSearching(displayed, isSearching, searchDirectory())
        applyToolbarSubtitle(stateful, displayed)
        if (stateful is Success) {
            binding.emptyView.fadeToVisibilityUnsafe(displayed.isEmpty())
        }
    }

    private fun searchDirectory(): Path? =
        if (viewModel.searchState.isSearching) viewModel.currentPath else null

    private fun displayedFiles(files: List<FileItem>): List<FileItem> {
        var result = files.filterNot {
            TrashLocations.isTrashDirectory(it.path)
        }
        if (!Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat) {
            result = result.filterNot { it.isHidden }
        }
        val query = viewModel.searchViewQuery
        if (SearchNameFilter.shouldApply(query, viewModel.searchState.isSearching)) {
            result = result.filter { SearchNameFilter.matches(it.path.name, query) }
        }
        return result
    }

    private fun updateShowHiddenFilesMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val showHiddenFiles = Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
        menuBinding.showHiddenFilesItem.isChecked = showHiddenFiles
    }

    private fun share() {
        shareFile(currentPath, MimeType.DIRECTORY)
    }

    private fun copyPath() {
        copyPath(currentPath)
    }

    private fun openInTerminal() {
        val path = currentPath
        if (path.isLinuxPath) {
            Terminal.open(path.toFile().path, requireContext())
        } else {
            // TODO
        }
    }

    override fun navigateTo(path: Path) {
        closeSearch()
        val state = layoutManager.onSaveInstanceState()
        viewModel.navigateTo(state!!, path)
    }

    override fun onCurrentItemClicked(path: Path) {
        // Tapping the current breadcrumb retries a folder that failed to load.
        if (shouldReloadOnCurrentBreadcrumbClick(viewModel.fileListStateful)) {
            refresh()
        }
    }

    override fun copyPath(path: Path) {
        clipboardManager.copyText(path.toUserFriendlyString(), requireContext())
    }

    override fun openInNewTab(path: Path) {
        openNewTab(path)
    }

    private fun onPickOptionsChanged(pickOptions: PickOptions?) {
        val title = if (pickOptions == null) {
            getString(R.string.file_list_title)
        } else {
            val count = if (pickOptions.allowMultiple) Int.MAX_VALUE else 1
            when (pickOptions.mode) {
                PickOptions.Mode.OPEN_FILE ->
                    getQuantityString(R.plurals.file_list_title_open_file, count)
                PickOptions.Mode.CREATE_FILE -> getString(R.string.file_list_title_create_file)
                PickOptions.Mode.OPEN_DIRECTORY ->
                    getQuantityString(R.plurals.file_list_title_open_directory, count)
            }
        }
        requireActivity().title = title
        updateTabBarVisibility()
        binding.breadcrumbLayout.openInNewTabEnabled = pickOptions == null
        updateNewTabMenuItem()
        updateSelectAllMenuItem()
        updateOverlayToolbar()
        updateBottomToolbar()
        adapter.pickOptions = pickOptions
    }

    private fun updateSelectAllMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val pickOptions = viewModel.pickOptions
        menuBinding.selectAllItem.isVisible = pickOptions == null || pickOptions.allowMultiple
    }

    private fun updateNewTabMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        menuBinding.newTabItem.isVisible = viewModel.pickOptions == null
    }

    private fun pickFiles(files: FileItemSet) {
        pickPaths(files.mapTo(linkedSetOf()) { it.path })
    }

    private fun pickPaths(paths: LinkedHashSet<Path>) {
        val intent = Intent().apply {
            val pickOptions = viewModel.pickOptions!!
            if (paths.size == 1) {
                val path = paths.single()
                data = path.fileProviderUri
                extraPath = path
            } else {
                val mimeTypes = pickOptions.mimeTypes.map { it.value }
                val items = paths.map { ClipData.Item(it.fileProviderUri) }
                clipData = ClipData::class.create(null, mimeTypes, items)
                extraPathList = paths.toList()
            }
            var flags =
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            if (!pickOptions.readOnly) {
                flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            }
            if (pickOptions.mode == PickOptions.Mode.OPEN_DIRECTORY) {
                flags = flags or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            }
            addFlags(flags)
        }
        requireActivity().run {
            setResult(Activity.RESULT_OK, intent)
            finish()
        }
    }

    private fun onSelectedFilesChanged(files: FileItemSet) {
        updateOverlayToolbar()
        adapter.replaceSelectedFiles(files)
    }

    private fun updateOverlayToolbar() {
        val files = viewModel.selectedFiles
        if (files.isEmpty()) {
            if (overlayActionMode.isActive) {
                overlayActionMode.finish()
            }
            return
        }
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            overlayActionMode.title = getString(R.string.file_list_select_title_format, files.size)
            overlayActionMode.setMenuResource(R.menu.file_list_pick)
            val menu = overlayActionMode.menu
            val isOpen = when (pickOptions.mode) {
                PickOptions.Mode.OPEN_FILE, PickOptions.Mode.OPEN_DIRECTORY -> true
                PickOptions.Mode.CREATE_FILE -> false
            }
            menu.findItem(R.id.action_open).isVisible = isOpen
            menu.findItem(R.id.action_create).isVisible = !isOpen
            menu.findItem(R.id.action_select_all).isVisible = pickOptions.allowMultiple
        } else {
            overlayActionMode.title = getString(R.string.file_list_select_title_format, files.size)
            overlayActionMode.setMenuResource(R.menu.file_list_select)
            val menu = overlayActionMode.menu
            val isAnyFileReadOnly = files.any { it.path.fileSystem.isReadOnly }
            menu.findItem(R.id.action_cut).isVisible = !isAnyFileReadOnly
            val areAllFilesArchivePaths = files.all { it.path.isArchivePath }
            menu.findItem(R.id.action_copy)
                .setIcon(
                    if (areAllFilesArchivePaths) {
                        R.drawable.extract_icon_control_normal_24dp
                    } else {
                        R.drawable.copy_icon_control_normal_24dp
                    }
                )
                .setTitle(
                    if (areAllFilesArchivePaths) {
                        R.string.file_list_select_action_extract
                    } else {
                        R.string.copy
                    }
                )
            menu.findItem(R.id.action_delete).isVisible = !isAnyFileReadOnly
            menu.findItem(R.id.action_play).isVisible = AudioFileListQueue.hasAudio(files)
            val areAllFilesArchiveFiles = files.all { it.isArchiveFile }
            menu.findItem(R.id.action_extract).isVisible = areAllFilesArchiveFiles
            val isCurrentPathReadOnly = viewModel.currentPath.fileSystem.isReadOnly
            menu.findItem(R.id.action_archive).isVisible = !isCurrentPathReadOnly
            menu.findItem(R.id.action_batch_rename).isVisible =
                files.size >= 2 && !isAnyFileReadOnly && files.none { it.path.isArchivePath } &&
                    !TrashLocations.isInTrash(viewModel.currentPath) &&
                    files.none { TrashLocations.isInTrash(it.path) }
        }
        if (!overlayActionMode.isActive) {
            binding.appBarLayout.setExpanded(true)
            binding.appBarLayout.addOnOffsetChangedListener(
                AppBarLayoutExpandHackListener(binding.recyclerView)
            )
            overlayActionMode.start(object : ToolbarActionMode.Callback {
                override fun onToolbarActionModeMenuItemClicked(
                    toolbarActionMode: ToolbarActionMode,
                    item: MenuItem
                ): Boolean = onOverlayActionModeMenuItemClicked(item)

                override fun onToolbarActionModeFinished(toolbarActionMode: ToolbarActionMode) {
                    onOverlayActionModeFinished()
                }
            })
        }
    }

    private fun onOverlayActionModeMenuItemClicked(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_open -> {
                pickFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_create -> {
                confirmReplaceFile(viewModel.selectedFiles.single())
                true
            }
            R.id.action_cut -> {
                cutFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_copy -> {
                copyFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_delete -> {
                confirmDeleteFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_extract -> {
                extractFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_archive -> {
                showCreateArchiveDialog(viewModel.selectedFiles)
                true
            }
            R.id.action_batch_rename -> {
                BatchRenameDialogFragment.show(viewModel.selectedFiles, this)
                true
            }
            R.id.action_share -> {
                shareFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_play -> {
                playSelectedFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_select_all -> {
                selectAllFiles()
                true
            }
            else -> false
        }

    private fun onOverlayActionModeFinished() {
        viewModel.clearSelectedFiles()
    }

    private fun confirmReplaceFile(file: FileItem) {
        viewModel.cancelCreateFileTargetCheck()
        val fileName = file.name
        binding.bottomCreateFileNameEdit.setText(fileName)
        binding.bottomCreateFileNameEdit.setSelection(0, fileName.asFileName().baseName.length)
        ConfirmReplaceFileDialogFragment.show(file.path, this)
    }

    private fun onCreateFileTargetChecked() {
        val target = viewModel.takeCreateFileTarget() ?: return
        // The user has typed another name since, and that one has not been checked.
        if (target.path.name != binding.bottomCreateFileNameEdit.text.toString()) {
            return
        }
        if (target.mayExist) {
            ConfirmReplaceFileDialogFragment.show(target.path, this)
        } else {
            pickPaths(linkedSetOf(target.path))
        }
    }

    override fun replaceFile(path: Path) {
        pickPaths(linkedSetOf(path))
    }

    private fun cutFiles(files: FileItemSet) {
        viewModel.addToPasteState(false, files)
        viewModel.selectFiles(files, false)
    }

    private fun copyFiles(files: FileItemSet) {
        viewModel.addToPasteState(true, files)
        viewModel.selectFiles(files, false)
    }

    override fun putDialogFiles(files: FileItemSet): String = viewModel.putDialogFiles(files)

    override fun getDialogFiles(key: String): FileItemSet? = viewModel.getDialogFiles(key)

    override fun releaseDialogFiles(key: String) {
        viewModel.releaseDialogFiles(key)
    }

    private fun confirmDeleteFiles(files: FileItemSet) {
        ConfirmDeleteFilesDialogFragment.show(files, this)
    }

    override fun deleteFiles(files: FileItemSet, permanently: Boolean) {
        val paths = makePathListForJob(files)
        if (permanently) {
            FileJobService.delete(paths, requireContext())
        } else {
            FileJobService.moveToTrash(paths, requireContext())
        }
        viewModel.selectFiles(files, false)
    }

    private fun extractFiles(files: FileItemSet) {
        copyFiles(files.mapTo(fileItemSetOf()) { it.createDummyArchiveRoot() })
        viewModel.selectFiles(files, false)
    }

    private fun showCreateArchiveDialog(files: FileItemSet) {
        CreateArchiveDialogFragment.show(files, this)
    }

    override fun archive(
        files: FileItemSet,
        name: String,
        format: Int,
        filter: Int,
        password: String?
    ) {
        val archiveFile = viewModel.currentPath.resolve(name)
        FileJobService.archive(
            makePathListForJob(files), archiveFile, format, filter, password, requireContext()
        )
        viewModel.selectFiles(files, false)
    }

    private fun shareFiles(files: FileItemSet) {
        // The selection stays if sharing failed, so that some files can be deselected.
        if (shareFiles(files.map { it.path }, files.map { it.mimeType })) {
            viewModel.selectFiles(files, false)
        }
    }

    private fun selectAllFiles() {
        adapter.selectAllFiles()
    }

    private fun onPasteStateChanged(pasteState: PasteState) {
        updateBottomToolbar()
    }

    private fun updateBottomToolbar() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            bottomActionMode.setMenuResource(R.menu.file_list_pick_bottom)
            val menu = bottomActionMode.menu
            when (pickOptions.mode) {
                PickOptions.Mode.CREATE_FILE -> {
                    bottomActionMode.title = null
                    binding.bottomCreateFileNameEdit.isVisible = true
                    val createMenuItem = menu.findItem(R.id.action_create)
                    binding.bottomCreateFileNameEdit.setOnEditorConfirmActionListener {
                        onBottomActionModeMenuItemClicked(createMenuItem)
                    }
                    if (!viewModel.isCreateFileNameEditInitialized) {
                        val fileName = pickOptions.fileName!!
                        binding.bottomCreateFileNameEdit.setText(fileName)
                        binding.bottomCreateFileNameEdit.setSelection(
                            0, fileName.asFileName().baseName.length
                        )
                        binding.bottomCreateFileNameEdit.requestFocus()
                        viewModel.isCreateFileNameEditInitialized = true
                    }
                    menu.findItem(R.id.action_open).isVisible = false
                    createMenuItem.isVisible = true
                }
                PickOptions.Mode.OPEN_DIRECTORY -> {
                    val path = viewModel.currentPath
                    val navigationRoot = NavigationRootMapLiveData.valueCompat[path]
                    val name = navigationRoot?.getName(requireContext()) ?: path.name
                    bottomActionMode.title =
                        getString(R.string.file_list_open_current_directory_format, name)
                    binding.bottomCreateFileNameEdit.isVisible = false
                    menu.findItem(R.id.action_open).isVisible = true
                    menu.findItem(R.id.action_create).isVisible = false
                }
                else -> {
                    if (bottomActionMode.isActive) {
                        bottomActionMode.finish()
                    }
                    return
                }
            }
        } else {
            val pasteState = viewModel.pasteState
            val files = pasteState.files
            if (files.isEmpty()) {
                if (bottomActionMode.isActive) {
                    bottomActionMode.finish()
                }
                return
            }
            val areAllFilesArchivePaths = files.all { it.path.isArchivePath }
            bottomActionMode.title = getString(
                if (pasteState.copy) {
                    if (areAllFilesArchivePaths) {
                        R.string.file_list_paste_extract_title_format
                    } else {
                        R.string.file_list_paste_copy_title_format
                    }
                } else {
                    R.string.file_list_paste_move_title_format
                }, files.size
            )
            binding.bottomCreateFileNameEdit.isVisible = false
            bottomActionMode.setMenuResource(R.menu.file_list_paste)
            val isCurrentPathReadOnly = viewModel.currentPath.fileSystem.isReadOnly
            bottomActionMode.menu.findItem(R.id.action_paste)
                .setTitle(
                    if (areAllFilesArchivePaths) R.string.file_list_paste_action_extract_here else R.string.paste
                )
                .isEnabled = !isCurrentPathReadOnly
        }
        if (!bottomActionMode.isActive) {
            bottomActionMode.start(object : ToolbarActionMode.Callback {
                override fun onToolbarNavigationIconClicked(toolbarActionMode: ToolbarActionMode) {
                    onBottomToolbarNavigationIconClicked()
                }

                override fun onToolbarActionModeMenuItemClicked(
                    toolbarActionMode: ToolbarActionMode,
                    item: MenuItem
                ): Boolean = onBottomActionModeMenuItemClicked(item)

                override fun onToolbarActionModeFinished(toolbarActionMode: ToolbarActionMode) {
                    onBottomActionModeFinished()
                }
            })
        }
    }

    private fun onBottomToolbarNavigationIconClicked() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            requireActivity().finish()
        } else {
            bottomActionMode.finish()
        }
    }

    private fun onBottomActionModeMenuItemClicked(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_open -> {
                pickPaths(linkedSetOf(viewModel.currentPath))
                true
            }
            R.id.action_create -> {
                val fileName = binding.bottomCreateFileNameEdit.text.toString()
                if (fileName.isEmpty()) {
                    showToast(R.string.file_list_create_file_name_error_empty)
                } else if (fileName.asFileNameOrNull() == null) {
                    showToast(R.string.file_list_create_file_name_error_invalid)
                } else {
                    viewModel.checkCreateFileTarget(viewModel.currentPath.resolve(fileName))
                }
                true
            }
            R.id.action_paste -> {
                pasteFiles(currentPath)
                true
            }
            else -> false
        }

    private fun onBottomActionModeFinished() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions == null) {
            viewModel.clearPasteState()
        }
    }

    private fun pasteFiles(targetDirectory: Path) {
        val pasteState = viewModel.pasteState
        if (viewModel.pasteState.copy) {
            FileJobService.copy(
                makePathListForJob(pasteState.files), targetDirectory, requireContext()
            )
        } else {
            FileJobService.move(
                makePathListForJob(pasteState.files), targetDirectory, requireContext()
            )
        }
        viewModel.clearPasteState()
    }

    private fun makePathListForJob(files: FileItemSet): List<Path> =
        files.map { it.path }.sortedBy { it.toUri() }

    private fun onFileNameEllipsizeChanged(fileNameEllipsize: TextUtils.TruncateAt) {
        adapter.nameEllipsize = fileNameEllipsize
    }

    private fun onShowFolderPreviewChanged(showFolderPreview: Boolean) {
        adapter.showFolderPreview = showFolderPreview
    }

    override fun clearSelectedFiles() {
        viewModel.clearSelectedFiles()
    }

    override fun selectFile(file: FileItem, selected: Boolean) {
        viewModel.selectFile(file, selected)
    }

    override fun selectFiles(files: FileItemSet, selected: Boolean) {
        viewModel.selectFiles(files, selected)
    }

    override fun openFile(file: FileItem) {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            if (file.attributes.isDirectory) {
                navigateTo(file.path)
            } else {
                when (pickOptions.mode) {
                    PickOptions.Mode.OPEN_FILE -> pickFiles(fileItemSetOf(file))
                    PickOptions.Mode.CREATE_FILE -> confirmReplaceFile(file)
                    PickOptions.Mode.OPEN_DIRECTORY -> {}
                }
            }
            return
        }
        if (file.mimeType.isApk) {
            openApk(file)
            return
        }
        if (file.isListable) {
            navigateTo(file.listablePath)
            return
        }
        openFileWithIntent(file, false)
    }

    private fun openApk(file: FileItem) {
        if (!file.isListable) {
            installApk(file)
            return
        }
        when (Settings.OPEN_APK_DEFAULT_ACTION.valueCompat) {
            OpenApkDefaultAction.INSTALL -> installApk(file)
            OpenApkDefaultAction.VIEW -> viewApk(file)
            OpenApkDefaultAction.ASK -> OpenApkDialogFragment.show(file, this)
        }
    }

    override fun installApk(file: FileItem) {
        val path = file.path
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (!path.isArchivePath) path.fileProviderUri else null
        } else {
            // PackageInstaller only supports file URI before N.
            if (path.isLinuxPath) Uri.fromFile(path.toFile()) else null
        }
        if (uri != null) {
            startActivitySafe(uri.createInstallPackageIntent())
        } else {
            FileJobService.installApk(path, requireContext())
        }
    }

    override fun viewApk(file: FileItem) {
        navigateTo(file.listablePath)
    }

    override fun openFileWith(file: FileItem) {
        openFileWithIntent(file, true)
    }

    private fun openFileWithIntent(file: FileItem, withChooser: Boolean) {
        val path = file.path
        val mimeType = file.mimeType
        if (path.isArchivePath) {
            FileJobService.open(path, mimeType, withChooser, requireContext())
        } else {
            val intent = path.fileProviderUri.createViewIntent(mimeType)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .apply {
                    extraPath = path
                    maybeAddImageViewerActivityExtras(this, path, mimeType)
                    if (!withChooser) {
                        maybeAddAudioPlayerActivityExtras(this, file)
                    }
                }
                .setOwnImageViewerComponent(mimeType, withChooser)
                .setOwnVideoPlayerComponent(mimeType, withChooser)
                .setOwnAudioPlayerComponent(mimeType, withChooser)
                .setOwnPdfViewerComponent(mimeType, withChooser)
                .let { if (withChooser) createOpenWithChooser(it, path, mimeType) else it }
            startActivitySafe(intent)
        }
    }

    /**
     * The chooser of "Open with". This app's own player or viewer of the type is listed by its
     * internal component, not through the exported alias, see [chooserWithOwnVideoPlayer].
     */
    private fun createOpenWithChooser(view: Intent, path: Path, mimeType: MimeType): Intent {
        val edit = EditFileActivity::class.createIntent()
            .putArgs(EditFileActivity.Args(path, mimeType))
        val openAs = OpenFileAsDialogActivity::class.createIntent()
            .putArgs(OpenFileAsDialogFragment.Args(path))
        fun own(className: String) =
            Intent(view).setComponent(ComponentName(BuildConfig.APPLICATION_ID, className))
        return when {
            mimeType.isAudio ->
                view.chooserWithOwnAudioPlayer(own(INTERNAL_AUDIO_PLAYER_CLASS_NAME), edit, openAs)
            mimeType.isVideo ->
                view.chooserWithOwnVideoPlayer(own(INTERNAL_VIDEO_PLAYER_CLASS_NAME), edit, openAs)
            mimeType.isPdf ->
                view.chooserWithOwnPdfViewer(own(INTERNAL_PDF_VIEWER_CLASS_NAME), edit, openAs)
            else -> view.withChooser(edit, openAs)
        }
    }

    /**
     * Opening an audio file plays the files of the list from there on, in the order of the list,
     * so the queue comes from our adapter like the one of the image viewer.
     */
    private fun maybeAddAudioPlayerActivityExtras(intent: Intent, file: FileItem) {
        if (!file.mimeType.isAudio) {
            return
        }
        val queue = AudioFileListQueue.forTap(adapterFiles(), file) ?: return
        AudioPlayRequest.putExtras(intent, queue.paths, queue.startIndex, queue.cover)
    }

    /** The files of the list as the user sees them: sorted, and with the search filter applied. */
    private fun adapterFiles(): List<FileItem> =
        (0..<adapter.itemCount).map { adapter.getItem(it) }

    private fun playSelectedFiles(files: Collection<FileItem>) {
        val queue = AudioFileListQueue.forSelection(adapterFiles(), files)
        if (queue == null) {
            showToast(R.string.audio_player_cannot_open)
            return
        }
        startActivitySafe(queue.createIntent(requireContext()))
        viewModel.clearSelectedFiles()
    }

    private fun maybeAddImageViewerActivityExtras(intent: Intent, path: Path, mimeType: MimeType) {
        if (!mimeType.isImage) {
            return
        }
        var paths = mutableListOf<Path>()
        // We need the ordered list from our adapter instead of the list from FileListLiveData.
        for (index in 0..<adapter.itemCount) {
            val file = adapter.getItem(index)
            val filePath = file.path
            if (file.mimeType.isImage || filePath == path) {
                paths.add(filePath)
            }
        }
        var position = paths.indexOf(path)
        if (position == -1) {
            return
        }
        // HACK: Don't send too many paths to avoid TransactionTooLargeException.
        if (paths.size > IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX) {
            val start = (position - IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX / 2)
                .coerceIn(0, paths.size - IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX)
            paths = paths.subList(start, start + IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX)
            position -= start
        }
        ImageViewerActivity.putExtras(intent, paths, position)
    }

    override fun cutFile(file: FileItem) {
        cutFiles(fileItemSetOf(file))
    }

    override fun copyFile(file: FileItem) {
        copyFiles(fileItemSetOf(file))
    }

    override fun confirmDeleteFile(file: FileItem) {
        confirmDeleteFiles(fileItemSetOf(file))
    }

    override fun showRenameFileDialog(file: FileItem) {
        RenameFileDialogFragment.show(file, this)
    }

    override fun hasFileWithName(name: String): Boolean = getFileWithName(name) != null

    private fun getFileWithName(name: String): FileItem? {
        val fileListData = viewModel.fileListStateful
        if (fileListData !is Success) {
            return null
        }
        return fileListData.value.find { it.name == name }
    }

    override fun batchRenameFiles(paths: List<java8.nio.file.Path>, newNames: List<String>) {
        FileJobService.batchRename(paths, newNames, requireContext())
        viewModel.clearSelectedFiles()
    }

    override fun renameFile(file: FileItem, newName: String) {
        FileJobService.rename(file.path, newName, requireContext())
        viewModel.selectFile(file, false)
    }

    override fun extractFile(file: FileItem) {
        copyFile(file.createDummyArchiveRoot())
    }

    override fun showCreateArchiveDialog(file: FileItem) {
        showCreateArchiveDialog(fileItemSetOf(file))
    }

    override fun shareFile(file: FileItem) {
        shareFile(file.path, file.mimeType)
    }

    private fun shareFile(path: Path, mimeType: MimeType) {
        shareFiles(listOf(path), listOf(mimeType))
    }

    /** Returns false if there are too many files to share at once. */
    // The system reports that as a plain RuntimeException, only its cause tells.
    @Suppress("TooGenericExceptionCaught")
    private fun shareFiles(paths: List<Path>, mimeTypes: List<MimeType>): Boolean {
        val uris = paths.map { it.fileProviderUri }
        val intent = uris.createSendStreamIntent(mimeTypes)
            .withChooser()
        try {
            startActivitySafe(intent)
        } catch (e: RuntimeException) {
            if (e.cause !is TransactionTooLargeException) {
                throw e
            }
            showToast(R.string.file_share_too_many_files)
            return false
        }
        return true
    }

    override fun copyPath(file: FileItem) {
        copyPath(file.path)
    }

    override fun addBookmark(file: FileItem) {
        addBookmark(file.path)
    }

    private fun addBookmark() {
        addBookmark(currentPath)
    }

    private fun addBookmark(path: Path) {
        val alreadyAdded = Settings.BOOKMARK_DIRECTORIES.valueCompat.any { it.path == path }
        if (!alreadyAdded) {
            BookmarkDirectories.add(BookmarkDirectory(null, path))
        }
        showToast(R.string.file_add_bookmark_success)
    }

    override fun createShortcut(file: FileItem) {
        createShortcut(file.path, file.mimeType)
    }

    private fun createShortcut() {
        createShortcut(currentPath, MimeType.DIRECTORY)
    }

    private fun createShortcut(path: Path, mimeType: MimeType) {
        val context = requireContext()
        val isDirectory = mimeType == MimeType.DIRECTORY
        val shortcutInfo = ShortcutInfoCompat.Builder(context, path.toString())
            .setShortLabel(path.name)
            .setIntent(
                if (isDirectory) {
                    FileListActivity.createViewIntent(path)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                } else {
                    ShortcutToken.attach(OpenFileActivity.createIntent(path, mimeType), path)
                }
            )
            .setIcon(
                IconCompat.createWithResource(
                    context, if (isDirectory) {
                        R.mipmap.directory_shortcut_icon
                    } else {
                        R.mipmap.file_shortcut_icon
                    }
                )
            )
            .build()
        ShortcutManagerCompat.requestPinShortcut(context, shortcutInfo, null)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            showToast(R.string.shortcut_created)
        }
    }

    override fun showPropertiesDialog(file: FileItem) {
        FilePropertiesDialogFragment.show(file, this)
    }

    private fun showCreateFileDialog() {
        CreateFileDialogFragment.show(this)
    }

    override fun createFile(name: String) {
        val path = currentPath.resolve(name)
        FileJobService.create(path, false, requireContext())
    }

    private fun showCreateDirectoryDialog() {
        CreateDirectoryDialogFragment.show(this)
    }

    override fun createDirectory(name: String) {
        val path = currentPath.resolve(name)
        pendingRevealPath = path
        FileJobService.create(path, true, requireContext())
    }

    override val currentPath: Path
        get() = viewModel.currentPath

    override fun navigateToRoot(path: Path) {
        closeSearch()
        viewModel.resetTo(path)
    }

    override fun navigateToDefaultRoot() {
        navigateToRoot(Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat)
    }

    override fun observeCurrentPath(owner: LifecycleOwner, observer: (Path) -> Unit) {
        viewModel.currentPathLiveData.observe(owner, observer)
    }

    override fun closeNavigationDrawer() {
        binding.drawerLayout?.closeDrawer(GravityCompat.START)
    }

    private fun ensureStorageAccess() {
        if (viewModel.isStorageAccessRequested) {
            return
        }
        if (Environment::class.supportsExternalStorageManager()) {
            if (!Environment.isExternalStorageManager()) {
                ShowRequestAllFilesAccessRationaleDialogFragment.show(this)
                viewModel.isStorageAccessRequested = true
            }
        } else if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            if (shouldShowRequestPermissionRationale(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                )) {
                ShowRequestStoragePermissionRationaleDialogFragment.show(this)
            } else {
                requestStoragePermission()
            }
            viewModel.isStorageAccessRequested = true
        }
    }

    override fun onShowRequestAllFilesAccessRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestAllFilesAccess()
        } else {
            viewModel.isStorageAccessRequested = false
            // This isn't an onActivityResult() callback so it's not delivered before calling
            // onResume(), and we need to do this manually.
            ensureNotificationPermission()
        }
    }

    private fun requestAllFilesAccess() {
        requestAllFilesAccessLauncher.launch(Unit)
    }

    private fun onRequestAllFilesAccessResult(isGranted: Boolean) {
        viewModel.isStorageAccessRequested = false
        if (isGranted) {
            refresh()
        }
    }

    override fun onShowRequestStoragePermissionRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestStoragePermission()
        } else {
            viewModel.isStorageAccessRequested = false
        }
    }

    private fun requestStoragePermission() {
        requestStoragePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun onRequestStoragePermissionResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isStorageAccessRequested = false
            refresh()
        } else if (shouldShowRequestPermissionRationale(
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        )) {
            ShowRequestStoragePermissionRationaleDialogFragment.show(this)
        } else {
            ShowRequestStoragePermissionInSettingsRationaleDialogFragment.show(this)
        }
    }

    override fun onShowRequestStoragePermissionInSettingsRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestStoragePermissionInSettings()
        } else {
            viewModel.isStorageAccessRequested = false
        }
    }

    private fun requestStoragePermissionInSettings() {
        requestStoragePermissionInSettingsLauncher.launch(Unit)
    }

    private fun onRequestStoragePermissionInSettingsResult(isGranted: Boolean) {
        viewModel.isStorageAccessRequested = false
        if (isGranted) {
            refresh()
        }
    }

    private fun ensureNotificationPermission() {
        if (viewModel.isNotificationPermissionRequested) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
                if (shouldShowRequestPermissionRationale(
                        android.Manifest.permission.POST_NOTIFICATIONS
                    )) {
                    ShowRequestNotificationPermissionRationaleDialogFragment.show(this)
                } else {
                    requestNotificationPermission()
                }
                viewModel.isNotificationPermissionRequested = true
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onShowRequestNotificationPermissionRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestNotificationPermission()
        } else {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestNotificationPermission() {
        requestNotificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onRequestNotificationPermissionResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isNotificationPermissionRequested = false
        } else if (shouldShowRequestPermissionRationale(
            android.Manifest.permission.POST_NOTIFICATIONS
        )) {
            ShowRequestNotificationPermissionRationaleDialogFragment.show(this)
        } else {
            ShowRequestNotificationPermissionInSettingsRationaleDialogFragment.show(this)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onShowRequestNotificationPermissionInSettingsRationaleResult(
        shouldRequest: Boolean
    ) {
        if (shouldRequest) {
            requestNotificationPermissionInSettings()
        } else {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestNotificationPermissionInSettings() {
        requestNotificationPermissionInSettingsLauncher.launch(Unit)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onRequestNotificationPermissionInSettingsResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    companion object {
        private const val ACTION_VIEW_DOWNLOADS =
            "me.zhanghai.android.files.intent.action.VIEW_DOWNLOADS"

        private const val IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX = 1000

        private const val STATE_OPEN_TABS = "open_tabs"
    }

    private class RequestAllFilesAccessContract : ActivityResultContract<Unit, Boolean>() {
        @RequiresApi(Build.VERSION_CODES.R)
        override fun createIntent(context: Context, input: Unit): Intent =
            Environment::class.createManageAppAllFilesAccessPermissionIntent(context.packageName)

        @RequiresApi(Build.VERSION_CODES.R)
        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            Environment.isExternalStorageManager()
    }

    private class RequestPermissionInSettingsContract(private val permissionName: String)
        : ActivityResultContract<Unit, Boolean>() {
        override fun createIntent(context: Context, input: Unit): Intent =
            Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            )

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            application.checkSelfPermissionCompat(permissionName) ==
                PackageManager.PERMISSION_GRANTED
    }

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    private class Binding private constructor(
        val root: View,
        val drawerLayout: DrawerLayout? = null,
        val persistentDrawerLayout: PersistentDrawerLayout? = null,
        val persistentBarLayout: PersistentBarLayout,
        val appBarLayout: CoordinatorAppBarLayout,
        val toolbar: Toolbar,
        val overlayToolbar: Toolbar,
        val tabBarLayout: View,
        val tabLayout: TabLayout,
        val addTabButton: View,
        val breadcrumbLayout: BreadcrumbLayout,
        val searchProgress: ProgressBar,
        val contentLayout: ViewGroup,
        val progress: ProgressBar,
        val errorText: TextView,
        val emptyView: View,
        val swipeRefreshLayout: SwipeRefreshLayout,
        val recyclerView: RecyclerView,
        val bottomBarLayout: ViewGroup,
        val bottomToolbar: Toolbar,
        val bottomCreateFileNameEdit: EditText,
        val speedDialView: SpeedDialView
    ) {
        companion object {
            fun inflate(
                inflater: LayoutInflater,
                root: ViewGroup?,
                attachToRoot: Boolean
            ): Binding {
                val binding = FileListFragmentBinding.inflate(inflater, root, attachToRoot)
                val bindingRoot = binding.root
                val includeBinding = FileListFragmentIncludeBinding.bind(bindingRoot)
                val appBarBinding = FileListFragmentAppBarIncludeBinding.bind(bindingRoot)
                val contentBinding = FileListFragmentContentIncludeBinding.bind(bindingRoot)
                val bottomBarBinding = FileListFragmentBottomBarIncludeBinding.bind(bindingRoot)
                val speedDialBinding = FileListFragmentSpeedDialIncludeBinding.bind(bindingRoot)
                return Binding(
                    bindingRoot, includeBinding.drawerLayout, includeBinding.persistentDrawerLayout,
                    includeBinding.persistentBarLayout, appBarBinding.appBarLayout,
                    appBarBinding.toolbar, appBarBinding.overlayToolbar,
                    appBarBinding.tabBarLayout, appBarBinding.tabLayout, appBarBinding.addTabButton,
                    appBarBinding.breadcrumbLayout, appBarBinding.searchProgress,
                    contentBinding.contentLayout,
                    contentBinding.progress, contentBinding.errorText, contentBinding.emptyView,
                    contentBinding.swipeRefreshLayout, contentBinding.recyclerView,
                    bottomBarBinding.bottomBarLayout, bottomBarBinding.bottomToolbar,
                    bottomBarBinding.bottomCreateFileNameEdit, speedDialBinding.speedDialView
                )
            }
        }
    }

    private class MenuBinding private constructor(
        val menu: Menu,
        val searchItem: MenuItem,
        val nowPlayingItem: MenuItem,
        val fileJobsItem: MenuItem,
        val viewSortItem: MenuItem,
        val viewListItem: MenuItem,
        val viewGridItem: MenuItem,
        val sortByNameItem: MenuItem,
        val sortByTypeItem: MenuItem,
        val sortBySizeItem: MenuItem,
        val sortByLastModifiedItem: MenuItem,
        val sortOrderAscendingItem: MenuItem,
        val sortDirectoriesFirstItem: MenuItem,
        val resetFolderViewSortItem: MenuItem,
        val useViewSortAsDefaultItem: MenuItem,
        val selectAllItem: MenuItem,
        val showHiddenFilesItem: MenuItem,
        val newTabItem: MenuItem
    ) {
        companion object {
            fun inflate(menu: Menu, inflater: MenuInflater): MenuBinding {
                inflater.inflate(R.menu.file_list, menu)
                return MenuBinding(
                    menu, menu.findItem(R.id.action_search),
                    menu.findItem(R.id.action_now_playing),
                    menu.findItem(R.id.action_file_jobs),
                    menu.findItem(R.id.action_view_sort),
                    menu.findItem(R.id.action_view_list), menu.findItem(R.id.action_view_grid),
                    menu.findItem(R.id.action_sort_by_name),
                    menu.findItem(R.id.action_sort_by_type),
                    menu.findItem(R.id.action_sort_by_size),
                    menu.findItem(R.id.action_sort_by_last_modified),
                    menu.findItem(R.id.action_sort_order_ascending),
                    menu.findItem(R.id.action_sort_directories_first),
                    menu.findItem(R.id.action_reset_folder_view_sort),
                    menu.findItem(R.id.action_use_view_sort_as_default),
                    menu.findItem(R.id.action_select_all),
                    menu.findItem(R.id.action_show_hidden_files),
                    menu.findItem(R.id.action_new_task)
                )
            }
        }
    }
}

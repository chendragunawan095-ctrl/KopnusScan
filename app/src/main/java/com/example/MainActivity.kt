package com.example

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.ScannedDocument
import com.example.ui.ScannerViewModel
import com.example.ui.screens.CameraScanScreen
import com.example.ui.screens.CropAdjustScreen
import com.example.ui.screens.EditPdfPagesScreen
import com.example.ui.screens.EnhanceStudioScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.IdCardMergeScreen
import com.example.ui.screens.PdfViewerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.KopnusScanTheme

object Routes {
    const val HOME = "home"
    const val CAMERA = "camera"
    const val CROP = "crop"
    const val ENHANCE = "enhance"
    const val VIEWER = "viewer/{docId}"
    const val EDIT_PDF = "edit_pdf/{docId}"
    const val ID_CARD_MERGE = "id_card_merge"
    const val SETTINGS = "settings"

    fun viewer(docId: String): String = "viewer/$docId"
    fun editPdf(docId: String): String = "edit_pdf/$docId"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        val app = application as KopnusScanApp
        setContent {
            KopnusScanTheme {
                val vm: ScannerViewModel = viewModel(
                    factory = ScannerViewModel.Factory(
                        repository = app.scanRepository,
                        preferences = app.userPreferences,
                    ),
                )
                KopnusScanRoot(vm = vm)
            }
        }
    }
}

@Composable
private fun KopnusScanRoot(vm: ScannerViewModel) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val libraryState by vm.libraryState.collectAsStateWithLifecycle()
    val draftState by vm.draftState.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val snackbarMessage by vm.snackbarMessage.collectAsStateWithLifecycle()
    val pendingScanDocType by vm.pendingScanDocType.collectAsStateWithLifecycle()
    val editingDocument by vm.editingDocument.collectAsStateWithLifecycle()

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearSnackbar()
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20),
    ) { uris ->
        if (uris.isNotEmpty()) {
            val activeEditDoc = vm.editingDocument.value
            vm.importPhotoUris(uris) {
                if (activeEditDoc != null) {
                    if (navController.currentDestination?.route?.startsWith("edit_pdf/") != true) {
                        navController.navigate(Routes.editPdf(activeEditDoc.id)) {
                            popUpTo(Routes.viewer(activeEditDoc.id))
                        }
                    }
                } else if (navController.currentDestination?.route != Routes.ENHANCE) {
                    navController.navigate(Routes.ENHANCE) {
                        popUpTo(Routes.HOME)
                    }
                }
            }
        }
    }

    fun launchGalleryPicker() {
        photoPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }

    fun shareDocument(doc: ScannedDocument) {
        val intent = vm.repository.buildShareIntent(doc)
        if (intent != null) {
            context.startActivity(Intent.createChooser(intent, "Bagikan PDF"))
        } else {
            vm.showMessage("File PDF tidak ditemukan.")
        }
    }

    fun shareMultipleDocuments(docs: List<ScannedDocument>) {
        val intent = vm.repository.buildMultiShareIntent(docs)
        if (intent != null) {
            context.startActivity(Intent.createChooser(intent, "Bagikan ${docs.size} PDF"))
        } else {
            vm.showMessage("File PDF tidak ditemukan.")
        }
    }

    fun sendToWhatsAppAdmin(docs: List<ScannedDocument>, folderLabel: String) {
        if (docs.isEmpty()) {
            vm.showMessage("Pilih minimal 1 PDF terlebih dahulu.")
            return
        }
        val adminNumber = settings.adminWhatsApp
        if (adminNumber.isBlank()) {
            vm.showMessage("Atur Nomor WA Admin terlebih dahulu di Pengaturan.")
            navController.navigate(Routes.SETTINGS)
            return
        }
        val intent = vm.repository.buildWhatsAppAdminShareIntent(
            docs = docs,
            adminPhoneNormalized = adminNumber,
            folderLabel = folderLabel,
        )
        if (intent != null) {
            runCatching {
                context.startActivity(intent)
                vm.markSentToWhatsApp(docs)
            }.onFailure {
                // Fallback to standard share sheet if WA direct intent fails on a custom ROM
                val fallback = vm.repository.buildWhatsAppAdminShareIntent(
                    docs = docs,
                    adminPhoneNormalized = "",
                    folderLabel = folderLabel,
                )
                if (fallback != null) {
                    context.startActivity(Intent.createChooser(fallback, "Kirim PDF ke Admin"))
                    vm.markSentToWhatsApp(docs)
                }
            }
        } else {
            vm.showMessage("File PDF tidak ditemukan.")
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = Routes.HOME,
            modifier = Modifier.fillMaxSize(),
        ) {
            composable(Routes.HOME) {
                HomeScreen(
                    uiState = libraryState,
                    onSearchChange = vm::setSearchQuery,
                    onSortChange = vm::setSortOption,
                    onToggleViewMode = vm::toggleViewMode,
                    onSelectFolderFilter = vm::selectFolderFilter,
                    onSetActiveFolder = vm::setActiveFolder,
                    onSendToWhatsAppAdmin = ::sendToWhatsAppAdmin,
                    onShareMultiple = ::shareMultipleDocuments,
                    onStartScan = {
                        vm.startFreshDraft()
                        navController.navigate(Routes.CAMERA)
                    },
                    onOpenIdCardMerge = {
                        navController.navigate(Routes.ID_CARD_MERGE)
                    },
                    onChecklistItemClick = { item ->
                        if (item.isComplete && item.matchingDocId != null) {
                            navController.navigate(Routes.viewer(item.matchingDocId))
                        } else {
                            vm.startFreshDraft(initialDocType = item.docType)
                            navController.navigate(Routes.CAMERA)
                        }
                    },
                    onImportGallery = {
                        vm.startFreshDraft()
                        launchGalleryPicker()
                    },
                    onOpenSettings = {
                        navController.navigate(Routes.SETTINGS)
                    },
                    onOpenDocument = { doc ->
                        navController.navigate(Routes.viewer(doc.id))
                    },
                    onShareDocument = ::shareDocument,
                    onDownloadDocument = vm::saveToDownloads,
                    onRenameDocument = { doc, newTitle -> vm.renameDocument(doc.id, newTitle) },
                    onDeleteDocument = { doc -> vm.deleteDocument(doc) },
                )
            }

            composable(Routes.CAMERA) {
                CameraScanScreen(
                    draftPages = draftState.pages,
                    activeFolderName = settings.activeFolderName,
                    defaultAutoCapture = settings.autoCaptureEnabled,
                    isProcessing = draftState.isBusy,
                    createCaptureFile = vm.repository::createDraftCaptureFile,
                    onCaptured = { file, quad ->
                        vm.addCapturedFile(file, quad) {
                            vm.showMessage("Halaman ${vm.draftState.value.pages.size} ditambahkan")
                        }
                    },
                    onImportGallery = { launchGalleryPicker() },
                    onOpenReview = {
                        val activeEditDoc = vm.editingDocument.value
                        if (activeEditDoc != null) {
                            navController.popBackStack(Routes.editPdf(activeEditDoc.id), inclusive = false)
                        } else {
                            navController.navigate(Routes.ENHANCE) {
                                popUpTo(Routes.HOME)
                            }
                        }
                    },
                    onBack = { navController.popBackStack() },
                )
            }

            composable(Routes.CROP) {
                CropAdjustScreen(
                    page = draftState.activePage,
                    isBusy = draftState.isBusy,
                    onQuadChange = vm::updateActiveQuad,
                    onAutoDetect = vm::autoDetectActivePage,
                    onRotate = vm::rotateActivePage,
                    onApply = { navController.popBackStack() },
                    onBack = { navController.popBackStack() },
                )
            }

            composable(Routes.ENHANCE) {
                EnhanceStudioScreen(
                    draft = draftState,
                    activeFolderName = settings.activeFolderName,
                    initialDocType = pendingScanDocType,
                    existingFolders = libraryState.folders.map { it.name },
                    defaultPaperSize = settings.defaultPaperSize,
                    defaultQuality = settings.defaultQuality,
                    defaultAutoSaveDownloads = settings.autoSaveToDownloads,
                    onSelectPage = vm::selectDraftPage,
                    onEditCrop = { navController.navigate(Routes.CROP) },
                    onRotatePage = vm::rotateActivePage,
                    onDeletePage = { idx ->
                        vm.removePage(idx)
                        if (vm.draftState.value.pages.isEmpty()) {
                            navController.popBackStack(Routes.HOME, inclusive = false)
                        }
                    },
                    onAddFromCamera = { navController.navigate(Routes.CAMERA) },
                    onAddFromGallery = { launchGalleryPicker() },
                    onFilterChange = vm::setFilter,
                    onAdjustmentsChange = vm::setAdjustments,
                    onExportPdf = { title, folder, docType, paper, quality, saveToDownloads ->
                        vm.exportPdf(
                            title = title,
                            folderName = folder,
                            docType = docType,
                            paperSize = paper,
                            quality = quality,
                            saveCopyToDownloads = saveToDownloads,
                        ) { savedDoc ->
                            navController.navigate(Routes.viewer(savedDoc.id)) {
                                popUpTo(Routes.HOME)
                            }
                            val savedMsg = if (savedDoc.devicePath.isNotBlank()) {
                                "Tersimpan: ${savedDoc.devicePath}"
                            } else {
                                "PDF ${savedDoc.title}.pdf tersimpan rapi!"
                            }
                            vm.showMessage(savedMsg)
                        }
                    },
                    onBack = {
                        navController.popBackStack(Routes.HOME, inclusive = false)
                    },
                )
            }

            composable(
                route = Routes.VIEWER,
                arguments = listOf(navArgument("docId") { type = NavType.StringType }),
            ) { entry ->
                val docId = entry.arguments?.getString("docId").orEmpty()
                val doc by vm.repository.observeDocument(docId).collectAsStateWithLifecycle(initialValue = null)
                PdfViewerScreen(
                    document = doc,
                    onShare = ::shareDocument,
                    onSendWhatsAppAdmin = { d ->
                        sendToWhatsAppAdmin(listOf(d), d.folderName)
                    },
                    onEditPages = { d ->
                        vm.startEditingPdf(d) {
                            navController.navigate(Routes.editPdf(d.id))
                        }
                    },
                    onDownload = vm::saveToDownloads,
                    onRename = { d, newTitle -> vm.renameDocument(d.id, newTitle) },
                    onDelete = { d ->
                        vm.deleteDocument(d) {
                            navController.popBackStack(Routes.HOME, inclusive = false)
                        }
                    },
                    onBack = { navController.popBackStack() },
                )
            }

            composable(
                route = Routes.EDIT_PDF,
                arguments = listOf(navArgument("docId") { type = NavType.StringType }),
            ) {
                EditPdfPagesScreen(
                    document = editingDocument,
                    pages = draftState.pages,
                    isBusy = draftState.isBusy,
                    onMovePage = vm::moveDraftPage,
                    onRotatePage = vm::rotateDraftPageAt,
                    onDeletePage = vm::removePage,
                    onAddFromCamera = { navController.navigate(Routes.CAMERA) },
                    onAddFromGallery = { launchGalleryPicker() },
                    onSaveChanges = {
                        vm.saveEditedPdf {
                            navController.popBackStack()
                        }
                    },
                    onBack = {
                        vm.clearEditingPdf()
                        navController.popBackStack()
                    },
                )
            }

            composable(Routes.ID_CARD_MERGE) {
                IdCardMergeScreen(
                    activeFolderName = settings.activeFolderName,
                    defaultFilter = settings.defaultFilter,
                    defaultQuality = settings.defaultQuality,
                    defaultAutoSaveDownloads = settings.autoSaveToDownloads,
                    isBusy = draftState.isBusy,
                    createCaptureFile = vm.repository::createDraftCaptureFile,
                    importImageUri = vm.repository::importImageUri,
                    onExportMerged = { frontFile, backFile, folder, cardType, filter, quality, saveToDownloads ->
                        vm.exportMergedIdCard(
                            frontFile = frontFile,
                            backFile = backFile,
                            folderName = folder,
                            cardType = cardType,
                            filter = filter,
                            quality = quality,
                            saveCopyToDownloads = saveToDownloads,
                        ) { savedDoc ->
                            navController.navigate(Routes.viewer(savedDoc.id)) {
                                popUpTo(Routes.HOME)
                            }
                            vm.showMessage("Kartu ${savedDoc.title}.pdf (1 lembar A4) tersimpan!")
                        }
                    },
                    onShowMessage = vm::showMessage,
                    onBack = { navController.popBackStack() },
                )
            }

            composable(Routes.SETTINGS) {
                SettingsScreen(
                    settings = settings,
                    onDefaultFilterChange = vm::setDefaultFilter,
                    onDefaultQualityChange = vm::setDefaultQuality,
                    onDefaultPaperSizeChange = vm::setDefaultPaperSize,
                    onAutoCaptureChange = vm::setAutoCapture,
                    onAutoSaveToDownloadsChange = vm::setAutoSaveToDownloads,
                    onAdminWhatsAppChange = vm::setAdminWhatsApp,
                    onBack = { navController.popBackStack() },
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 24.dp),
        )

        if (draftState.isBusy) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 8.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = draftState.busyMessage.ifEmpty { "Memproses…" },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

package com.pcremote.client.ui.connection

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pcremote.client.BuildConfig
import com.pcremote.client.data.update.*
import com.pcremote.client.ui.*
import com.pcremote.client.ui.theme.*
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Callbacks for the Settings App updates page. */
data class UpdateActions(
    val onAutoCheckChange: (Boolean) -> Unit = {},
    val onCheckNow: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onInstall: () -> Unit = {},
    val onOpenInstallSettings: () -> Unit = {},
    val onOpenReleasePage: () -> Unit = {},
    val onDismissNotice: () -> Unit = {},
    val onDeleteDownload: () -> Unit = {},
)

/** Quiet dot indicator matching the existing keyboard-hint dot style. */
@Composable
internal fun UpdateBadgeDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(HintDot),
    )
}

internal fun installedVersionLabel(update: UpdateUiState): String? =
    update.installedVersionName.trim().takeIf { it.isNotEmpty() }?.let { "v$it" }

/** Single-line summary shown under Settings -> Check for updates. */
internal fun updateEntryDetail(update: UpdateUiState, isPreview: Boolean = BuildConfig.IS_PREVIEW): String {
    if (isPreview) return "Disabled in preview build"
    return when (val s = update.status) {
        UpdateStatus.Idle -> installedVersionLabel(update)?.let { "Installed $it" } ?: "Check GitHub Releases"
        UpdateStatus.Checking -> "Checking GitHub Releases…"
        UpdateStatus.UpToDate -> installedVersionLabel(update)?.let { "Up to date · $it" } ?: "Up to date"
        is UpdateStatus.Available -> "Update available · v${s.release.versionName}"
        is UpdateStatus.Downloading -> {
            val pct = s.fraction?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
            "Downloading v${s.release.versionName}$pct"
        }
        is UpdateStatus.Verifying -> "Verifying v${s.release.versionName}…"
        is UpdateStatus.ReadyToInstall -> "Ready to install · v${s.release.versionName}"
        is UpdateStatus.PermissionRequired -> "Allow installs for v${s.release.versionName}"
        is UpdateStatus.InstallerLaunched -> "Installer opened · v${s.release.versionName}"
        is UpdateStatus.SignatureIncompatible -> "Reinstall needed for v${s.release.versionName}"
        is UpdateStatus.DeviceIncompatible -> "Incompatible with this device"
        is UpdateStatus.Error -> s.release?.let { "Update error · v${it.versionName}" } ?: "Update check failed"
    }
}

@Composable
internal fun UpdateSettingsContent(
    update: UpdateUiState,
    actions: UpdateActions,
    isPreview: Boolean = BuildConfig.IS_PREVIEW,
) {
    OnThisPhone {
        if (isPreview) {
            OutlineCard(Modifier.testTag("update_preview_disabled_card"), gap = 8.dp) {
                Text("Preview build", style = Section)
                Text(
                    "In-app updates are disabled in PcRemote Preview so production PcRemote is never replaced or modified.",
                    color = TextSecondary,
                    style = Detail,
                )
                Text(
                    "Installed: v${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})",
                    Modifier.testTag("update_preview_identity"),
                    color = TextSecondary,
                    style = Detail,
                )
            }
            return@OnThisPhone
        }
        val installedLabel = installedVersionLabel(update) ?: "Unknown"
        OutlineCard(Modifier.testTag("update_installed_card"), gap = 8.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Installed version", color = TextSecondary, style = Detail)
                    val suffix = if (update.installedIsDebug) " (debug)" else ""
                    Text(
                        "$installedLabel$suffix",
                        Modifier.testTag("update_installed_version"),
                        style = Section,
                    )
                }
            }
            val lastChecked = update.lastCheckedEpochMs?.let(::formatLastChecked) ?: "Not checked yet"
            Text(
                "Last checked: $lastChecked",
                Modifier.testTag("update_last_checked"),
                color = TextSecondary,
                style = Detail,
            )
            OutlineButton(
                label = if (update.status is UpdateStatus.Checking) "Checking…" else "Check for updates",
                modifier = Modifier.fillMaxWidth().testTag("btn_manual_check_updates"),
                enabled = !update.isBusy,
                icon = Glyphs.Restart,
                click = actions.onCheckNow,
            )
        }

        SwitchRow(
            name = "Automatic update checks",
            detail = "Check GitHub Releases periodically with low network usage",
            tag = "switch_auto_updates",
            checked = update.autoCheckEnabled,
            change = actions.onAutoCheckChange,
        )

        when (val status = update.status) {
            UpdateStatus.Idle -> Unit

            UpdateStatus.Checking -> {
                OutlineCard(Modifier.testTag("update_checking_card"), gap = 8.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SpinningLoader(TextPrimary)
                        Text(
                            "Checking GitHub Releases…",
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = Body,
                        )
                    }
                    IndeterminateProgressBar()
                    OutlineButton(
                        label = "Cancel",
                        modifier = Modifier.fillMaxWidth().testTag("btn_update_cancel"),
                        click = actions.onCancel,
                    )
                }
            }

            UpdateStatus.UpToDate -> {
                OutlineCard(Modifier.testTag("update_up_to_date_card"), gap = 6.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Glyphs.Check, null, Modifier.size(20.dp), StatusConnectedColor)
                        Text("You’re up to date", style = Section)
                    }
                    Text(
                        "Installed $installedLabel matches the latest stable release on GitHub.",
                        color = TextSecondary,
                        style = Detail,
                    )
                }
            }

            is UpdateStatus.Error -> {
                val release = status.release
                if (release != null) {
                    ReleaseUpdateCard(update, release, status, actions)
                } else {
                    OutlineCard(Modifier.testTag("update_error_card"), gap = 10.dp) {
                        Caution(status.message, Modifier.testTag("update_error_caution"))
                        ActionTile(
                            name = "Retry",
                            modifier = Modifier.fillMaxWidth().testTag("btn_update_retry"),
                            icon = Glyphs.Restart,
                            label = "Retry",
                            primary = true,
                            click = actions.onCheckNow,
                        )
                        LinkButton(
                            label = "Open GitHub Releases",
                            modifier = Modifier.fillMaxWidth().testTag("btn_update_open_github"),
                            click = actions.onOpenReleasePage,
                        )
                    }
                }
            }

            is UpdateStatus.Available -> ReleaseUpdateCard(update, status.release, status, actions)
            is UpdateStatus.Downloading -> ReleaseUpdateCard(update, status.release, status, actions)
            is UpdateStatus.Verifying -> ReleaseUpdateCard(update, status.release, status, actions)
            is UpdateStatus.ReadyToInstall -> ReleaseUpdateCard(update, status.release, status, actions)
            is UpdateStatus.PermissionRequired -> ReleaseUpdateCard(update, status.release, status, actions)
            is UpdateStatus.InstallerLaunched -> ReleaseUpdateCard(update, status.release, status, actions)
            is UpdateStatus.SignatureIncompatible -> ReleaseUpdateCard(update, status.release, status, actions)
            is UpdateStatus.DeviceIncompatible -> ReleaseUpdateCard(update, status.release, status, actions)
        }
    }
}

@Composable
private fun ReleaseUpdateCard(
    update: UpdateUiState,
    release: ReleaseInfo,
    status: UpdateStatus,
    actions: UpdateActions,
) {
    val installedLabel = installedVersionLabel(update) ?: "Current"
    OutlineCard(Modifier.testTag("update_release_card"), gap = 10.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val heading = when (status) {
                is UpdateStatus.ReadyToInstall -> "Verified update ready"
                is UpdateStatus.SignatureIncompatible -> "Signature mismatch"
                is UpdateStatus.DeviceIncompatible -> "Incompatible update"
                else -> "Update available"
            }
            Text(heading, style = Section)
            Text(
                "$installedLabel → v${release.versionName}",
                Modifier.testTag("update_version_summary"),
                color = StatusNoteBlue,
                style = Body,
            )
            val meta = listOfNotNull(
                release.publishedAt?.let(::formatPublishedDate),
                release.apkSizeBytes.takeIf { it > 0L }?.let(::formatByteSize),
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, color = TextSecondary, style = Detail)
            }
        }

        if (update.installedIsDebug && status is UpdateStatus.Available) {
            Caution(
                "This debug build uses a different signing key than official releases. " +
                    "Upgrading to a release-signed APK requires a one-time reinstall from GitHub Releases.",
                Modifier.testTag("update_debug_migration_note"),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Release notes", color = TextSecondary, style = Category)
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(FieldSurface, RoundedCornerShape(12.dp))
                    .border(1.dp, FieldLine, RoundedCornerShape(12.dp))
                    .padding(12.dp),
            ) {
                Text(
                    release.releaseNotes.ifBlank { "No release notes provided." },
                    Modifier.testTag("update_release_notes"),
                    color = TextPrimary,
                    style = Detail,
                )
            }
        }

        when (status) {
            is UpdateStatus.Available -> {
                ActionTile(
                    name = "Download update",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_download"),
                    icon = Glyphs.Download,
                    label = "Download update",
                    primary = true,
                    click = actions.onDownload,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    Arrangement.SpaceBetween,
                    Alignment.CenterVertically,
                ) {
                    if (update.hasUnseenUpdate) {
                        LinkButton(
                            label = "Dismiss notice",
                            modifier = Modifier.testTag("btn_update_dismiss"),
                            click = actions.onDismissNotice,
                        )
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    LinkButton(
                        label = "Open on GitHub",
                        modifier = Modifier.testTag("btn_update_open_github"),
                        click = actions.onOpenReleasePage,
                    )
                }
            }

            is UpdateStatus.Downloading -> {
                val frac = status.fraction
                val label = if (frac != null) {
                    "Downloading… ${formatByteSize(status.bytesDownloaded)} / ${formatByteSize(status.totalBytes)} (${(frac * 100).toInt()}%)"
                } else {
                    "Downloading… ${formatByteSize(status.bytesDownloaded)}"
                }
                Text(
                    label,
                    Modifier.testTag("update_download_progress_text").semantics { liveRegion = LiveRegionMode.Polite },
                    color = TextSecondary,
                    style = Detail,
                )
                if (frac != null) {
                    DownloadProgressBar(frac)
                } else {
                    IndeterminateProgressBar()
                }
                OutlineButton(
                    label = "Cancel",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_cancel"),
                    click = actions.onCancel,
                )
            }

            is UpdateStatus.Verifying -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpinningLoader(TextPrimary)
                    Text(
                        "Verifying SHA-256 checksum & signing certificate…",
                        Modifier.testTag("update_verifying_text").semantics { liveRegion = LiveRegionMode.Polite },
                        style = Detail,
                    )
                }
                IndeterminateProgressBar()
                OutlineButton(
                    label = "Cancel",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_cancel"),
                    click = actions.onCancel,
                )
            }

            is UpdateStatus.ReadyToInstall -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Glyphs.Check, null, Modifier.size(18.dp), StatusConnectedColor)
                    Text(
                        "Integrity, package identity, and signing certificate verified",
                        Modifier.testTag("update_verified_label"),
                        color = StatusConnectedColor,
                        style = Detail,
                    )
                }
                Hint("Your saved PCs, PINs, and settings are preserved during compatible updates.", "update_preserve_hint")
                ActionTile(
                    name = "Install update",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_install"),
                    icon = Glyphs.Download,
                    label = "Install update",
                    primary = true,
                    click = actions.onInstall,
                )
                OutlineButton(
                    label = "Delete download",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_delete"),
                    click = actions.onDeleteDownload,
                )
            }

            is UpdateStatus.PermissionRequired -> {
                Caution(
                    "Allow PcRemote to install updates in Android settings, then return here and tap Install update.",
                    Modifier.testTag("update_permission_caution"),
                )
                ActionTile(
                    name = "Open install settings",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_permission_settings"),
                    primary = true,
                    click = actions.onOpenInstallSettings,
                )
                OutlineButton(
                    label = "Install update",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_install"),
                    click = actions.onInstall,
                )
                OutlineButton(
                    label = "Delete download",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_delete"),
                    click = actions.onDeleteDownload,
                )
            }

            is UpdateStatus.InstallerLaunched -> {
                Hint(
                    "Android’s package installer was opened. Confirm the update there — your settings and saved PCs stay intact.",
                    "update_installer_launched_hint",
                )
                OutlineButton(
                    label = "Open installer again",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_install"),
                    click = actions.onInstall,
                )
                OutlineButton(
                    label = "Delete download",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_delete"),
                    click = actions.onDeleteDownload,
                )
            }

            is UpdateStatus.SignatureIncompatible -> {
                val explanation = if (status.installedIsDebug) {
                    "This debug build is signed with a different certificate than the official release. " +
                        "Note any phone settings, uninstall this debug build, and install v${release.versionName} " +
                        "from GitHub Releases once. Future releases will update in-place."
                } else {
                    "Update blocked: the downloaded APK’s signing certificate does not match the installed app. " +
                        "The downloaded file was deleted for your safety."
                }
                Caution(explanation, Modifier.testTag("update_signature_caution"))
                val fpParts = listOfNotNull(
                    status.installedFingerprint?.let { "Installed: $it" },
                    status.candidateFingerprint?.let { "Downloaded: $it" },
                )
                if (fpParts.isNotEmpty()) {
                    Text(fpParts.joinToString("\n"), color = TextSecondary, style = Detail)
                }
                ActionTile(
                    name = "Open GitHub Release",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_open_github"),
                    icon = Glyphs.Launch,
                    label = "Open GitHub Release",
                    primary = true,
                    click = actions.onOpenReleasePage,
                )
            }

            is UpdateStatus.DeviceIncompatible -> {
                Caution(status.reason, Modifier.testTag("update_incompatible_caution"))
                OutlineButton(
                    label = "Open GitHub Release",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_open_github"),
                    icon = Glyphs.Launch,
                    click = actions.onOpenReleasePage,
                )
            }

            is UpdateStatus.Error -> {
                Caution(status.message, Modifier.testTag("update_error_caution"))
                ActionTile(
                    name = "Retry download",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_download"),
                    icon = Glyphs.Download,
                    label = "Retry download",
                    primary = true,
                    click = actions.onDownload,
                )
                LinkButton(
                    label = "Open on GitHub",
                    modifier = Modifier.fillMaxWidth().testTag("btn_update_open_github"),
                    click = actions.onOpenReleasePage,
                )
            }

            UpdateStatus.Idle, UpdateStatus.Checking, UpdateStatus.UpToDate -> Unit
        }
    }
}

/** Determinate progress track matching [IndeterminateProgressBar] visually. */
@Composable
internal fun DownloadProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val clamped = fraction.coerceIn(0f, 1f)
    Canvas(
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .height(8.dp)
            .clip(CircleShape)
            .background(ControlSurface)
            .border(1.dp, FieldLine, CircleShape)
            .testTag("update_download_progress_bar")
            .clearAndSetSemantics {},
    ) {
        val width = size.width * clamped
        if (width > 1f) {
            val radius = CornerRadius(size.height / 2f, size.height / 2f)
            drawRoundRect(
                color = StatusNoteBlue,
                topLeft = Offset.Zero,
                size = Size(width, size.height),
                cornerRadius = radius,
            )
        }
    }
}

private fun formatLastChecked(epochMs: Long): String =
    runCatching {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))
    }.getOrDefault("Recently")

private fun formatPublishedDate(iso: String): String? {
    val parsed = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(iso)
    }.getOrNull() ?: return iso.take(10).takeIf { it.length == 10 }
    return runCatching {
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(parsed)
    }.getOrNull()
}

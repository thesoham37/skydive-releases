package com.soham.skydive.actions

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import kotlinx.coroutines.delay

/**
 * Abstraction over Android intent launching and clipboard operations so [ActionBroker]
 * stays cleanly unit-testable without AccessibilityService or shell execution.
 */
interface ActionPlatformAdapter {
    fun canLaunchApp(packageName: String): Boolean
    fun launchApp(packageName: String): Boolean
    fun canResolveUrl(url: String): Boolean
    fun openUrl(url: String): Boolean
    fun shareText(text: String, title: String?): Boolean
    fun draftEmail(to: String?, subject: String?, body: String?): Boolean
    fun hasSetAlarmPermission(): Boolean
    fun setAlarm(hour: Int, minute: Int, label: String?): Boolean
    fun copyText(label: String, text: String): Boolean
}

class AndroidActionPlatformAdapter(
    private val context: Context,
) : ActionPlatformAdapter {
    private val packageManager: PackageManager get() = context.packageManager

    override fun canLaunchApp(packageName: String): Boolean {
        return packageManager.getLaunchIntentForPackage(packageName) != null
    }

    override fun launchApp(packageName: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafely(intent)
    }

    override fun canResolveUrl(url: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        return intent.resolveActivity(packageManager) != null
    }

    override fun openUrl(url: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent)
    }

    override fun shareText(text: String, title: String?): Boolean {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (!title.isNullOrBlank()) {
                putExtra(Intent.EXTRA_SUBJECT, title)
            }
        }
        val chooser = Intent.createChooser(sendIntent, title ?: "Share").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(chooser)
    }

    override fun draftEmail(to: String?, subject: String?, body: String?): Boolean {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            if (!to.isNullOrBlank()) {
                putExtra(Intent.EXTRA_EMAIL, arrayOf(to.trim()))
            }
            if (!subject.isNullOrBlank()) {
                putExtra(Intent.EXTRA_SUBJECT, subject)
            }
            if (!body.isNullOrBlank()) {
                putExtra(Intent.EXTRA_TEXT, body)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(packageManager) == null) return false
        return startSafely(intent)
    }

    override fun hasSetAlarmPermission(): Boolean {
        return context.checkSelfPermission(SET_ALARM_PERMISSION) == PackageManager.PERMISSION_GRANTED
    }

    override fun setAlarm(hour: Int, minute: Int, label: String?): Boolean {
        if (!hasSetAlarmPermission()) return false
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (!label.isNullOrBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(packageManager) == null) return false
        return startSafely(intent)
    }

    override fun copyText(label: String, text: String): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        return true
    }

    private fun startSafely(intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    companion object {
        const val SET_ALARM_PERMISSION = "com.android.alarm.permission.SET_ALARM"
    }
}

/**
 * Policy-enforcing broker for typed action proposals.
 * Validates schema, risk gate, explicit user approval, Android intent resolution, and permissions.
 * Uses only narrow official Android intents; zero AccessibilityService and zero shell execution.
 */
class ActionBroker(
    private val platformAdapter: ActionPlatformAdapter,
) {
    fun requiresExplicitApproval(proposal: ActionProposal): Boolean {
        return proposal.approvalRequired ||
            proposal.risk == ActionRisk.ELEVATED ||
            proposal.risk == ActionRisk.SENSITIVE
    }

    suspend fun parseAndExecute(
        rawJson: String,
        userApproved: Boolean,
    ): ActionExecutionOutcome {
        return when (val parsed = ActionProposalParser.parse(rawJson)) {
            is ActionParseResult.Rejected -> ActionExecutionOutcome.Rejected(
                actionId = null,
                reason = parsed.reason,
                errorCode = parsed.errorCode,
            )
            is ActionParseResult.Valid -> execute(parsed.proposal, userApproved)
        }
    }

    suspend fun execute(
        proposal: ActionProposal,
        userApproved: Boolean,
    ): ActionExecutionOutcome {
        val validation = ActionProposalParser.validateProposal(proposal)
        if (validation is ActionParseResult.Rejected) {
            return ActionExecutionOutcome.Rejected(
                actionId = proposal.actionId,
                reason = validation.reason,
                errorCode = validation.errorCode,
            )
        }

        if (proposal.kind == ActionKind.MANUAL_HANDOFF) {
            return ActionExecutionOutcome.ManualHandoff(
                actionId = proposal.actionId,
                reason = "Model requested manual user step",
                userInstruction = proposal.humanSummary,
            )
        }

        if (requiresExplicitApproval(proposal) && !userApproved) {
            return ActionExecutionOutcome.ApprovalRequired(
                actionId = proposal.actionId,
                risk = proposal.risk,
                summary = proposal.humanSummary,
            )
        }

        return try {
            when (proposal.kind) {
                ActionKind.OPEN_APP -> {
                    val pkg = proposal.target.packageName.orEmpty()
                    if (!platformAdapter.canLaunchApp(pkg)) {
                        ActionExecutionOutcome.ManualHandoff(
                            actionId = proposal.actionId,
                            reason = "App '$pkg' is not installed or has no launchable activity",
                            userInstruction = "Open $pkg manually to continue: ${proposal.humanSummary}",
                        )
                    } else if (platformAdapter.launchApp(pkg)) {
                        ActionExecutionOutcome.Executed(proposal.actionId, "Launched $pkg")
                    } else {
                        ActionExecutionOutcome.Failed(proposal.actionId, "Failed to start launch intent for $pkg")
                    }
                }

                ActionKind.OPEN_URL -> {
                    val url = (proposal.target.url ?: proposal.arguments["url"]).orEmpty()
                    if (!platformAdapter.canResolveUrl(url)) {
                        ActionExecutionOutcome.ManualHandoff(
                            actionId = proposal.actionId,
                            reason = "No handler app available for URL",
                            userInstruction = "Open this link manually: $url",
                        )
                    } else if (platformAdapter.openUrl(url)) {
                        ActionExecutionOutcome.Executed(proposal.actionId, "Opened URL via Android VIEW intent")
                    } else {
                        ActionExecutionOutcome.Failed(proposal.actionId, "Failed to open URL intent")
                    }
                }

                ActionKind.SHARE_TEXT -> {
                    val text = proposal.arguments["text"].orEmpty()
                    val title = proposal.arguments["title"] ?: proposal.target.label
                    if (platformAdapter.shareText(text, title)) {
                        ActionExecutionOutcome.Executed(proposal.actionId, "Opened Android share sheet")
                    } else {
                        ActionExecutionOutcome.ManualHandoff(
                            actionId = proposal.actionId,
                            reason = "Share chooser could not be started",
                            userInstruction = proposal.humanSummary,
                        )
                    }
                }

                ActionKind.DRAFT_EMAIL -> {
                    val ok = platformAdapter.draftEmail(
                        to = proposal.arguments["to"],
                        subject = proposal.arguments["subject"],
                        body = proposal.arguments["body"],
                    )
                    if (ok) {
                        ActionExecutionOutcome.Executed(proposal.actionId, "Opened email draft composer")
                    } else {
                        ActionExecutionOutcome.ManualHandoff(
                            actionId = proposal.actionId,
                            reason = "No email app available to compose draft",
                            userInstruction = proposal.humanSummary,
                        )
                    }
                }

                ActionKind.SET_ALARM -> {
                    val hour = proposal.arguments["hour"]?.toIntOrNull()
                    val minute = proposal.arguments["minute"]?.toIntOrNull()
                    if (hour == null || minute == null) {
                        ActionExecutionOutcome.Rejected(
                            proposal.actionId,
                            "Invalid alarm time arguments",
                            "INVALID_ALARM_TIME",
                        )
                    } else if (!platformAdapter.hasSetAlarmPermission()) {
                        ActionExecutionOutcome.PermissionMissing(
                            actionId = proposal.actionId,
                            permission = AndroidActionPlatformAdapter.SET_ALARM_PERMISSION,
                            reason = "SET_ALARM permission is not granted in this build",
                        )
                    } else if (platformAdapter.setAlarm(hour, minute, proposal.arguments["label"])) {
                        ActionExecutionOutcome.Executed(
                            proposal.actionId,
                            "Opened clock alarm setup for %02d:%02d".format(hour, minute),
                        )
                    } else {
                        ActionExecutionOutcome.ManualHandoff(
                            actionId = proposal.actionId,
                            reason = "Clock app did not handle SET_ALARM intent",
                            userInstruction = "Set alarm for %02d:%02d manually".format(hour, minute),
                        )
                    }
                }

                ActionKind.COPY_TEXT -> {
                    val text = proposal.arguments["text"].orEmpty()
                    val label = proposal.target.label ?: "SKYDIVE"
                    if (platformAdapter.copyText(label, text)) {
                        ActionExecutionOutcome.Executed(proposal.actionId, "Copied text to clipboard")
                    } else {
                        ActionExecutionOutcome.Failed(proposal.actionId, "Clipboard service unavailable")
                    }
                }

                ActionKind.WAIT -> {
                    val durationMs = (proposal.arguments["duration_ms"]?.toLongOrNull() ?: 0L).coerceIn(0L, 60_000L)
                    if (durationMs > 0L) delay(durationMs)
                    ActionExecutionOutcome.Executed(proposal.actionId, "Waited ${durationMs}ms")
                }

                ActionKind.MANUAL_HANDOFF -> ActionExecutionOutcome.ManualHandoff(
                    actionId = proposal.actionId,
                    reason = "Manual handoff",
                    userInstruction = proposal.humanSummary,
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ActionExecutionOutcome.Failed(
                actionId = proposal.actionId,
                reason = "Action execution error: ${e.javaClass.simpleName}",
                cause = e,
            )
        }
    }
}

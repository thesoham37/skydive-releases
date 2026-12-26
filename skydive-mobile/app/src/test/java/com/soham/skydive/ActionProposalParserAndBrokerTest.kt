package com.soham.skydive

import com.soham.skydive.actions.ActionBroker
import com.soham.skydive.actions.ActionExecutionOutcome
import com.soham.skydive.actions.ActionKind
import com.soham.skydive.actions.ActionParseResult
import com.soham.skydive.actions.ActionPlatformAdapter
import com.soham.skydive.actions.ActionProposalParser
import com.soham.skydive.actions.ActionRisk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionProposalParserAndBrokerTest {

    private class FakePlatformAdapter(
        var appInstalled: Boolean = true,
        var urlResolvable: Boolean = true,
        var alarmPermission: Boolean = true,
    ) : ActionPlatformAdapter {
        var launchedPackage: String? = null
        var openedUrl: String? = null
        var sharedText: String? = null
        var copiedText: String? = null

        override fun canLaunchApp(packageName: String): Boolean = appInstalled
        override fun launchApp(packageName: String): Boolean {
            launchedPackage = packageName
            return appInstalled
        }

        override fun canResolveUrl(url: String): Boolean = urlResolvable
        override fun openUrl(url: String): Boolean {
            openedUrl = url
            return urlResolvable
        }

        override fun shareText(text: String, title: String?): Boolean {
            sharedText = text
            return true
        }

        override fun draftEmail(to: String?, subject: String?, body: String?): Boolean = true
        override fun hasSetAlarmPermission(): Boolean = alarmPermission
        override fun setAlarm(hour: Int, minute: Int, label: String?): Boolean = alarmPermission
        override fun copyText(label: String, text: String): Boolean {
            copiedText = text
            return true
        }
    }

    @Test
    fun parsesValidOpenUrlProposal() {
        val json = """
            {
              "schema_version": 1,
              "task_id": "task-01",
              "action_id": "step-01",
              "kind": "open_url",
              "target": { "url": "https://developer.android.com" },
              "arguments": {},
              "expected_state": "Browser displays Android documentation",
              "risk": "low",
              "approval_required": false,
              "human_summary": "Open Android developer docs in the browser"
            }
        """.trimIndent()

        val result = ActionProposalParser.parse(json)
        assertTrue(result is ActionParseResult.Valid)
        val proposal = (result as ActionParseResult.Valid).proposal
        assertEquals(ActionKind.OPEN_URL, proposal.kind)
        assertEquals(ActionRisk.LOW, proposal.risk)
        assertEquals("https://developer.android.com", proposal.target.url)
    }

    @Test
    fun rejectsUnknownActionKindFailClosed() {
        val json = """
            {
              "schema_version": 1,
              "task_id": "task-01",
              "action_id": "step-02",
              "kind": "run_shell_command",
              "target": {},
              "arguments": {},
              "expected_state": "Command ran",
              "risk": "low",
              "approval_required": false,
              "human_summary": "Execute unknown action"
            }
        """.trimIndent()

        val result = ActionProposalParser.parse(json)
        assertTrue(result is ActionParseResult.Rejected)
    }

    @Test
    fun rejectsMalformedJsonAndUnknownExtraKeys() {
        assertTrue(ActionProposalParser.parse("{not valid json").let { it is ActionParseResult.Rejected })

        val extraField = """
            {
              "schema_version": 1,
              "task_id": "task-01",
              "action_id": "step-03",
              "kind": "copy_text",
              "target": {},
              "arguments": { "text": "hello" },
              "expected_state": "Copied",
              "risk": "low",
              "approval_required": false,
              "human_summary": "Copy greeting",
              "executable_payload": "rm -rf /"
            }
        """.trimIndent()
        assertTrue(ActionProposalParser.parse(extraField) is ActionParseResult.Rejected)
    }

    @Test
    fun rejectsShellInjectionAndForbiddenArgumentKeys() {
        val forbiddenKey = """
            {
              "schema_version": 1,
              "task_id": "task-01",
              "action_id": "step-04",
              "kind": "manual_handoff",
              "target": {},
              "arguments": { "command": "ls -la" },
              "expected_state": "Done",
              "risk": "low",
              "approval_required": false,
              "human_summary": "Attempt command arg"
            }
        """.trimIndent()
        assertTrue(ActionProposalParser.parse(forbiddenKey) is ActionParseResult.Rejected)

        val commandSubstitution = """
            {
              "schema_version": 1,
              "task_id": "task-01",
              "action_id": "step-05",
              "kind": "copy_text",
              "target": {},
              "arguments": { "text": "${'$'}(adb shell id)" },
              "expected_state": "Copied",
              "risk": "low",
              "approval_required": false,
              "human_summary": "Copy text with injection"
            }
        """.trimIndent()
        assertTrue(ActionProposalParser.parse(commandSubstitution) is ActionParseResult.Rejected)
    }

    @Test
    fun brokerRefusesUnapprovedElevatedActionEvenIfFlagFalse() = runTest {
        val adapter = FakePlatformAdapter()
        val broker = ActionBroker(adapter)
        val json = """
            {
              "schema_version": 1,
              "task_id": "task-02",
              "action_id": "step-01",
              "kind": "draft_email",
              "target": {},
              "arguments": { "to": "team@example.com", "subject": "Update" },
              "expected_state": "Email draft opened",
              "risk": "elevated",
              "approval_required": false,
              "human_summary": "Draft an email to team@example.com"
            }
        """.trimIndent()

        val refused = broker.parseAndExecute(json, userApproved = false)
        assertTrue(refused is ActionExecutionOutcome.ApprovalRequired)

        val approved = broker.parseAndExecute(json, userApproved = true)
        assertTrue(approved is ActionExecutionOutcome.Executed)
    }

    @Test
    fun brokerReturnsManualHandoffWhenAppMissing() = runTest {
        val adapter = FakePlatformAdapter(appInstalled = false)
        val broker = ActionBroker(adapter)
        val json = """
            {
              "schema_version": 1,
              "task_id": "task-03",
              "action_id": "step-01",
              "kind": "open_app",
              "target": { "package_name": "com.example.missing" },
              "arguments": {},
              "expected_state": "App opened",
              "risk": "low",
              "approval_required": false,
              "human_summary": "Open Example App"
            }
        """.trimIndent()

        val outcome = broker.parseAndExecute(json, userApproved = true)
        assertTrue(outcome is ActionExecutionOutcome.ManualHandoff)
        assertFalse(adapter.launchedPackage != null)
    }
}

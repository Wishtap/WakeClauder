package dev.wakeclaude

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log

/** Opens Claude, trying the system assistant path first when asked to. */
object AssistantLauncher {

    const val CLAUDE_PACKAGE = "com.anthropic.claude"
    private const val TAG = "WakeClaude"

    /** @return a short label for what was opened, or null if nothing could be launched. */
    fun launch(context: Context, mode: LaunchMode): String? {
        val candidates = buildList<Pair<String, Intent>> {
            if (mode == LaunchMode.ASSISTANT) {
                // ACTION_ASSIST goes to the default digital assistant app's assist activity.
                add("assistant" to Intent(Intent.ACTION_ASSIST))
            }
            context.packageManager.getLaunchIntentForPackage(CLAUDE_PACKAGE)?.let {
                add("Claude app" to it)
            }
        }

        for ((label, intent) in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            try {
                context.startActivity(intent)
                Log.i(TAG, "Launched $label")
                return label
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "No handler for $label")
            } catch (e: SecurityException) {
                Log.w(TAG, "Blocked launching $label", e)
            }
        }
        return null
    }
}

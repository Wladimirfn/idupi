package com.idupi.app.data.phone.guardian

import com.idupi.app.data.phone.shell.ShellMode
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.StandbyBucket

/**
 * Pure level -> bridge steps (phone-guardian T2).
 *
 * `none` restores (background allow + standby active); `background` ignores the
 * background; `strict` adds standby restricted; `stop` adds a force-stop only
 * on the screen-off pass. Every step is reversible and none disables or
 * uninstalls anything.
 */
object GuardianPlan {

    fun steps(entry: GuardianEntry, screenOff: Boolean): List<ShellOperation> {
        val packageName = entry.packageName
        return when (entry.level) {
            GuardianLevel.NONE -> restore(packageName)
            GuardianLevel.BACKGROUND -> listOf(
                ShellOperation.Background(packageName, ShellMode.IGNORE)
            )
            GuardianLevel.STRICT -> listOf(
                ShellOperation.Background(packageName, ShellMode.IGNORE),
                ShellOperation.Standby(packageName, StandbyBucket.RESTRICTED),
            )
            GuardianLevel.STOP -> buildList {
                add(ShellOperation.Background(packageName, ShellMode.IGNORE))
                add(ShellOperation.Standby(packageName, StandbyBucket.RESTRICTED))
                if (screenOff) add(ShellOperation.ForceStop(packageName))
            }
        }
    }

    /** Undo of every level: the source app behaves normally again. */
    fun restore(packageName: String): List<ShellOperation> = listOf(
        ShellOperation.Background(packageName, ShellMode.ALLOW),
        ShellOperation.Standby(packageName, StandbyBucket.ACTIVE),
    )
}

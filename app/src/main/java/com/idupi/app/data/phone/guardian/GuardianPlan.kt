package com.idupi.app.data.phone.guardian

import com.idupi.app.data.phone.shell.ShellMode
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.StandbyBucket

/**
 * Pure level -> bridge steps (phone-guardian T2).
 *
 * `none` restores the state recorded before the first restriction; `background`
 * ignores the background; `strict` adds standby restricted; `stop` adds a
 * force-stop only on the screen-off pass. Every step is reversible and none
 * disables or uninstalls anything.
 *
 * Restore never guesses: it writes back the AppOps mode and standby bucket the
 * package had before IDUPI touched it. Buckets that cannot be set through
 * `am` (`exempted`, `never`) are left alone, and an entry without a recorded
 * original keeps the old allow/active pair.
 */
object GuardianPlan {

    fun steps(entry: GuardianEntry, screenOff: Boolean): List<ShellOperation> {
        val packageName = entry.packageName
        return when (entry.level) {
            GuardianLevel.NONE -> restore(entry)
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

    /**
     * Exact undo of every level: back to the recorded original. An original
     * with no readable dimension yields no steps, which leaves the package as
     * it currently is instead of loosening it.
     */
    fun restore(entry: GuardianEntry): List<ShellOperation> {
        val original = entry.original ?: return restore(entry.packageName)
        return buildList {
            ShellMode.fromWire(original.runAnyInBackground)?.let { mode ->
                add(ShellOperation.Background(entry.packageName, mode))
            }
            original.standbyBucket()?.let { bucket ->
                add(ShellOperation.Standby(entry.packageName, bucket))
            }
        }
    }

    /** Fallback for a row that never recorded its original. */
    fun restore(packageName: String): List<ShellOperation> = listOf(
        ShellOperation.Background(packageName, ShellMode.ALLOW),
        ShellOperation.Standby(packageName, StandbyBucket.ACTIVE),
    )
}

/**
 * The bucket that `am set-standby-bucket` can write. `exempted` and `never`
 * have no setter in `am`, so restore skips them and leaves the bucket alone.
 */
internal fun GuardianOriginal.standbyBucket(): StandbyBucket? = when (standby) {
    "active" -> StandbyBucket.ACTIVE
    "working_set" -> StandbyBucket.WORKING_SET
    "frequent" -> StandbyBucket.FREQUENT
    "rare" -> StandbyBucket.RARE
    "restricted" -> StandbyBucket.RESTRICTED
    else -> null
}

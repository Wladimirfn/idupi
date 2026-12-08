package com.idupi.app.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Bespoke IDUPI icon family ("soul-icons" geometric DNA).
 *
 * Product metaphor: a sovereign local beacon & encrypted tunnel linking phone,
 * computer, home, car, and biology without cloud surveillance.
 *
 * Shared family rules across every glyph:
 * - Strict 24x24 viewport with comfortable 2.5px optical margin
 * - Unified 1.85 stroke width, round caps and round joins
 * - Rounded protective enclosures + directional local arcs + focal core dot
 * - Zero text inside glyphs; inherits tint from Compose LocalContentColor
 */
object IdupiIcons {

    private const val STROKE = 1.85f
    private const val SUBTLE_ALPHA = 0.62f
    private val INK = SolidColor(Color.Black)

    /** Terminal: rounded sovereign console frame + prompt chevron + live core node. */
    val Terminal: ImageVector by lazy {
        icon("IdupiTerminal") {
            stroke {
                roundedRect(3f, 4.5f, 18f, 15f, 3.2f)
                moveTo(7.5f, 9.5f); lineTo(10.8f, 12f); lineTo(7.5f, 14.5f)
                moveTo(12.6f, 14.5f); lineTo(16.5f, 14.5f)
            }
            dot(16.2f, 9.2f, 1.1f)
        }
    }

    /** Deliveries: encrypted transfer beam dropping cleanly into a device dock. */
    val Deliveries: ImageVector by lazy {
        icon("IdupiDeliveries") {
            stroke {
                moveTo(12f, 4f); lineTo(12f, 14.5f)
                moveTo(8.2f, 10.8f); lineTo(12f, 14.6f); lineTo(15.8f, 10.8f)
                moveTo(4.5f, 15.5f); verticalLineTo(17.2f)
                quadTo(4.5f, 19.5f, 6.8f, 19.5f); horizontalLineTo(17.2f)
                quadTo(19.5f, 19.5f, 19.5f, 17.2f); verticalLineTo(15.5f)
            }
            dot(12f, 4f, 1.15f, alpha = SUBTLE_ALPHA)
        }
    }

    /** Processes: guarded telemetry bars inside a rounded frame with safety pulse dot. */
    val Processes: ImageVector by lazy {
        icon("IdupiProcesses") {
            stroke {
                roundedRect(3.2f, 4f, 17.6f, 16f, 3.2f)
                moveTo(7.2f, 9f); horizontalLineTo(13.8f)
                moveTo(7.2f, 12.2f); horizontalLineTo(16.8f)
                moveTo(7.2f, 15.4f); horizontalLineTo(12.2f)
            }
            dot(16.5f, 9f, 1.15f)
        }
    }

    /** Dashboard: asymmetric bento telemetry panels + live sovereign status dot. */
    val Dashboard: ImageVector by lazy {
        icon("IdupiDashboard") {
            stroke {
                roundedRect(3.5f, 3.5f, 7.2f, 9.2f, 2.2f)
                roundedRect(13.3f, 3.5f, 7.2f, 6.2f, 2.2f)
                roundedRect(13.3f, 12.2f, 7.2f, 8.3f, 2.2f)
                roundedRect(3.5f, 15.2f, 7.2f, 5.3f, 2.2f)
            }
            dot(7.1f, 8.1f, 1.1f)
        }
    }

    /** Home: local architectural roof enclosing a private LAN wave arc (no cloud). */
    val Home: ImageVector by lazy {
        icon("IdupiHome") {
            stroke {
                moveTo(3.5f, 11.2f); lineTo(12f, 4.2f); lineTo(20.5f, 11.2f)
                moveTo(6f, 10.2f); verticalLineTo(17.8f)
                quadTo(6f, 19.8f, 8f, 19.8f); horizontalLineTo(16f)
                quadTo(18f, 19.8f, 18f, 17.8f); verticalLineTo(10.2f)
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(9.4f, 14.3f); quadTo(12f, 12.1f, 14.6f, 14.3f)
            }
            dot(12f, 16.7f, 1.15f)
        }
    }

    /** Projects: rounded blueprint folder with an active workspace dot. */
    val Projects: ImageVector by lazy {
        icon("IdupiProjects") {
            stroke {
                moveTo(3.5f, 7.5f)
                quadTo(3.5f, 5.5f, 5.5f, 5.5f); horizontalLineTo(9.4f)
                lineTo(11.4f, 7.8f); horizontalLineTo(18.5f)
                quadTo(20.5f, 7.8f, 20.5f, 9.8f); verticalLineTo(16.8f)
                quadTo(20.5f, 18.8f, 18.5f, 18.8f); horizontalLineTo(5.5f)
                quadTo(3.5f, 18.8f, 3.5f, 16.8f); close()
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(8f, 13.4f); horizontalLineTo(13.5f)
            }
            dot(16.4f, 13.4f, 1.1f)
        }
    }

    /** Alerts: refined bell contour with sovereign attention wave and focal clapper. */
    val Alerts: ImageVector by lazy {
        icon("IdupiAlerts") {
            stroke {
                moveTo(6.2f, 15.8f); horizontalLineTo(17.8f)
                lineTo(16.4f, 13.5f); verticalLineTo(10.2f)
                quadTo(16.4f, 5.6f, 12f, 5.6f)
                quadTo(7.6f, 5.6f, 7.6f, 10.2f); verticalLineTo(13.5f); close()
                moveTo(10f, 18.8f); quadTo(12f, 20.4f, 14f, 18.8f)
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(18.5f, 6.8f); quadTo(20.3f, 8.6f, 20.1f, 11.2f)
            }
            dot(12f, 3.6f, 1.05f)
        }
    }

    /** Agenda: rounded calendar tile with dual pins and focused event block. */
    val Agenda: ImageVector by lazy {
        icon("IdupiAgenda") {
            stroke {
                roundedRect(3.8f, 5.4f, 16.4f, 14.8f, 3f)
                moveTo(8.2f, 3.6f); verticalLineTo(6.8f)
                moveTo(15.8f, 3.6f); verticalLineTo(6.8f)
                moveTo(4f, 10f); horizontalLineTo(20f)
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(8f, 14.6f); horizontalLineTo(12.2f)
            }
            dot(15.8f, 14.6f, 1.25f)
        }
    }

    /** Health: protective heart vessel enclosing a biometric pulse trace. */
    val Health: ImageVector by lazy {
        icon("IdupiHealth") {
            stroke {
                moveTo(12f, 19.6f)
                curveTo(12f, 19.6f, 4.2f, 14.8f, 4.2f, 9.2f)
                curveTo(4.2f, 6.4f, 6.4f, 4.5f, 8.9f, 4.5f)
                curveTo(10.5f, 4.5f, 11.4f, 5.4f, 12f, 6.4f)
                curveTo(12.6f, 5.4f, 13.5f, 4.5f, 15.1f, 4.5f)
                curveTo(17.6f, 4.5f, 19.8f, 6.4f, 19.8f, 9.2f)
                curveTo(19.8f, 14.8f, 12f, 19.6f, 12f, 19.6f)
                close()
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(7.4f, 11.6f); lineTo(9.8f, 11.6f); lineTo(11.1f, 9.2f)
                lineTo(12.9f, 13.6f); lineTo(14.2f, 11.6f); lineTo(16.6f, 11.6f)
            }
        }
    }

    /** Finance: rounded ledger wallet with a sealed card seam and balance dot. */
    val Finance: ImageVector by lazy {
        icon("IdupiFinance") {
            stroke {
                roundedRect(3.5f, 6.2f, 17f, 12.6f, 3f)
                moveTo(3.7f, 10.4f); horizontalLineTo(20.3f)
                moveTo(7.2f, 14.9f); horizontalLineTo(11.4f)
            }
            dot(16.4f, 14.9f, 1.2f)
        }
    }

    /** Remote Desktop: desktop viewport bridged cleanly to a pocket control node. */
    val Remote: ImageVector by lazy {
        icon("IdupiRemote") {
            stroke {
                roundedRect(3.2f, 4.5f, 17.6f, 12f, 2.8f)
                moveTo(8.5f, 19.8f); horizontalLineTo(15.5f)
                moveTo(12f, 16.5f); verticalLineTo(19.6f)
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(8.8f, 10.5f); lineTo(12f, 8.3f); lineTo(15.2f, 10.5f)
            }
            dot(12f, 12.2f, 1.15f)
        }
    }

    /** Settings: sovereign precision dial with concentric ring and active core. */
    val Settings: ImageVector by lazy {
        icon("IdupiSettings") {
            stroke {
                circle(12f, 12f, 6.8f)
                moveTo(12f, 3.2f); verticalLineTo(5.2f)
                moveTo(12f, 18.8f); verticalLineTo(20.8f)
                moveTo(3.2f, 12f); horizontalLineTo(5.2f)
                moveTo(18.8f, 12f); horizontalLineTo(20.8f)
                moveTo(5.8f, 5.8f); lineTo(7.2f, 7.2f)
                moveTo(16.8f, 16.8f); lineTo(18.2f, 18.2f)
                moveTo(18.2f, 5.8f); lineTo(16.8f, 7.2f)
                moveTo(7.2f, 16.8f); lineTo(5.8f, 18.2f)
            }
            dot(12f, 12f, 2.2f)
        }
    }

    /** Connection: twin P2P nodes bridged by an encrypted mesh arc. */
    val Connection: ImageVector by lazy {
        icon("IdupiConnection") {
            stroke {
                circle(6.2f, 12f, 2.6f)
                circle(17.8f, 12f, 2.6f)
                moveTo(8.8f, 10.2f); quadTo(12f, 6.8f, 15.2f, 10.2f)
                moveTo(15.2f, 13.8f); quadTo(12f, 17.2f, 8.8f, 13.8f)
            }
            dot(12f, 12f, 1.1f)
        }
    }

    /** Appearance: harmonic palette ring with three curated tone nodes. */
    val Appearance: ImageVector by lazy {
        icon("IdupiAppearance") {
            stroke {
                circle(12f, 12f, 8.2f)
                moveTo(12f, 3.8f); quadTo(16.5f, 12f, 12f, 20.2f)
            }
            dot(8.4f, 9.2f, 1.25f)
            dot(8.4f, 14.8f, 1.25f, alpha = SUBTLE_ALPHA)
            dot(15.4f, 12f, 1.25f)
        }
    }

    /** Phone Assistant: pocket handset emitting local voice arcs. */
    val PhoneAssistant: ImageVector by lazy {
        icon("IdupiPhoneAssistant") {
            stroke {
                roundedRect(5.2f, 3.5f, 9.8f, 17f, 2.6f)
                moveTo(9f, 17.5f); horizontalLineTo(11.2f)
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(17.5f, 8.8f); quadTo(19.8f, 11.8f, 17.5f, 14.8f)
                moveTo(19.6f, 6.8f); quadTo(22.4f, 11.8f, 19.6f, 16.8f)
            }
            dot(10.1f, 10.2f, 1.25f)
        }
    }

    /** Phone Shell: elevated system bridge frame with command chevrons. */
    val PhoneShell: ImageVector by lazy {
        icon("IdupiPhoneShell") {
            stroke {
                roundedRect(4.5f, 3.5f, 15f, 17f, 3f)
                moveTo(8.5f, 9.6f); lineTo(11.3f, 12f); lineTo(8.5f, 14.4f)
                moveTo(12.8f, 14.4f); horizontalLineTo(15.8f)
            }
            dot(15.4f, 7.2f, 1.05f, alpha = SUBTLE_ALPHA)
        }
    }

    /** Accounts: sovereign identity ring with concentric halo. */
    val Accounts: ImageVector by lazy {
        icon("IdupiAccounts") {
            stroke {
                circle(12f, 8.5f, 3.2f)
                moveTo(5.2f, 19.2f); quadTo(6.2f, 14.5f, 12f, 14.5f)
                quadTo(17.8f, 14.5f, 18.8f, 19.2f)
            }
            dot(18.2f, 6.6f, 1.15f, alpha = SUBTLE_ALPHA)
        }
    }

    /** Shield: anti-panic cryptographic crest with verified check core. */
    val Shield: ImageVector by lazy {
        icon("IdupiShield") {
            stroke {
                moveTo(12f, 3.5f)
                lineTo(19f, 6.3f); verticalLineTo(11.5f)
                curveTo(19f, 16.2f, 15.8f, 18.9f, 12f, 20.5f)
                curveTo(8.2f, 18.9f, 5f, 16.2f, 5f, 11.5f)
                verticalLineTo(6.3f); close()
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(9.1f, 12.1f); lineTo(11.1f, 14.1f); lineTo(15.2f, 9.9f)
            }
        }
    }

    /** Vehicle: clean automotive silhouette with cabin arch, wheels, and IDUCar beacon dot. */
    val Vehicle: ImageVector by lazy {
        icon("IdupiVehicle") {
            stroke {
                moveTo(4f, 14f)
                lineTo(6.2f, 8.6f)
                quadTo(7f, 6.8f, 9f, 6.8f)
                horizontalLineTo(15f)
                quadTo(17f, 6.8f, 17.8f, 8.6f)
                lineTo(20f, 14f)
                verticalLineTo(17.5f)
                quadTo(20f, 18.6f, 18.8f, 18.6f)
                horizontalLineTo(5.2f)
                quadTo(4f, 18.6f, 4f, 17.5f)
                close()
                moveTo(5.2f, 13.4f)
                horizontalLineTo(18.8f)
            }
            stroke(alpha = SUBTLE_ALPHA) {
                moveTo(7.4f, 18.6f); verticalLineTo(20f)
                moveTo(16.6f, 18.6f); verticalLineTo(20f)
            }
            dot(7.8f, 15.9f, 1.0f)
            dot(16.2f, 15.9f, 1.0f)
            dot(12f, 10.3f, 1.05f, alpha = SUBTLE_ALPHA)
        }
    }

    /** Every icon in the IDUPI bespoke family, exposed for automated family verification tests. */
    val all: List<ImageVector>
        get() = listOf(
            Terminal,
            Deliveries,
            Processes,
            Dashboard,
            Home,
            Vehicle,
            Projects,
            Alerts,
            Agenda,
            Health,
            Finance,
            Remote,
            Settings,
            Connection,
            Appearance,
            PhoneAssistant,
            PhoneShell,
            Accounts,
            Shield,
        )

    private inline fun icon(name: String, build: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(build).build()

    private inline fun ImageVector.Builder.stroke(
        alpha: Float = 1f,
        width: Float = STROKE,
        block: PathBuilder.() -> Unit,
    ) {
        path(
            fill = null,
            stroke = INK,
            strokeAlpha = alpha,
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }

    private fun ImageVector.Builder.dot(cx: Float, cy: Float, r: Float, alpha: Float = 1f) {
        path(
            fill = INK,
            fillAlpha = alpha,
            pathFillType = PathFillType.NonZero,
        ) {
            circle(cx, cy, r)
        }
    }

    private fun PathBuilder.roundedRect(x: Float, y: Float, w: Float, h: Float, r: Float) {
        val right = x + w
        val bottom = y + h
        moveTo(x + r, y)
        horizontalLineTo(right - r)
        quadTo(right, y, right, y + r)
        verticalLineTo(bottom - r)
        quadTo(right, bottom, right - r, bottom)
        horizontalLineTo(x + r)
        quadTo(x, bottom, x, bottom - r)
        verticalLineTo(y + r)
        quadTo(x, y, x + r, y)
        close()
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = false, cx - r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = false, cx + r, cy)
        close()
    }
}

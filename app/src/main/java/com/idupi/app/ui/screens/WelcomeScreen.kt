package com.idupi.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.R
import com.idupi.app.ui.theme.*

@Composable
fun WelcomeScreen(
    onEnterDemo: () -> Unit,
    onConfigureConnection: () -> Unit
) {
    val context = LocalContext.current
    val emblemShape = RoundedCornerShape(24.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateBg)
            .padding(AppSpacing.xxl)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(AppSpacing.xxxl))

            // Central Brand Emblem and Tagline
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppSpacing.lg)
            ) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(emblemShape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(PrimaryIndigo, AccentPurple)
                            )
                        )
                        .border(1.5.dp, Color.White.copy(alpha = 0.25f), emblemShape),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.idupi_mark),
                        contentDescription = "IDUPI",
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimary),
                        modifier = Modifier.size(50.dp)
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.xs)
                ) {
                    Text(
                        text = "IDUPI",
                        color = TextPrimary,
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-1).sp,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Tu ecosistema soberano, sin nube",
                        color = TextSecondary,
                        style = AppTypography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Options container card
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AppShapes.card)
                    .background(SlateCard)
                    .border(1.dp, SlateBorder, AppShapes.card)
                    .padding(AppSpacing.xl)
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Selecciona un modo de inicio",
                        color = TextPrimary,
                        style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.padding(bottom = AppSpacing.xs)
                    )

                    // 1. Configure Connection (primary CTA)
                    Button(
                        onClick = onConfigureConnection,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryIndigo,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = AppShapes.button
                    ) {
                        Text("Configurar conexión", style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.Bold))
                    }

                    // 2. Enter in Demo Mode
                    FilledTonalButton(
                        onClick = onEnterDemo,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = SlateSurfaceElevated,
                            contentColor = TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = AppShapes.button
                    ) {
                        Text("Entrar en modo demo", style = AppTypography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                    }

                    // 3. Scan QR (Coming Soon)
                    OutlinedButton(
                        onClick = {
                            Toast.makeText(context, "Escanear QR estará disponible próximamente.", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = TextSecondary
                        ),
                        border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = AppShapes.button
                    ) {
                        Text("Escanear QR de emparejamiento", style = AppTypography.bodyLarge)
                    }
                }
            }

            // Bottom Footer
            Text(
                text = "IDUPI · Cliente privado y cifrado",
                color = TextSecondary.copy(alpha = 0.65f),
                style = AppTypography.labelSmall,
                modifier = Modifier.padding(bottom = AppSpacing.sm)
            )
        }
    }
}

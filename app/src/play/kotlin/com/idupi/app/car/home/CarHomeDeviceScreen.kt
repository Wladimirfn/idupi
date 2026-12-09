package com.idupi.app.car.home

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import com.idupi.app.R
import kotlinx.coroutines.launch

/**
 * One device: its state and one-touch on/off. Explicit buttons instead of a
 * toggle because several drivers cannot report whether the device is on.
 */
class CarHomeDeviceScreen(
    carContext: CarContext,
    private val gateway: CarHomeGateway,
    private val tile: CarHomeTile,
) : Screen(carContext) {

    private var stateText = carContext.getString(R.string.car_home_reading)
    private var busy = false

    init {
        lifecycleScope.launch {
            val result = gateway.state(tile)
            // A press that arrived first owns the line.
            if (!busy) show(result)
        }
    }

    override fun onGetTemplate(): Template {
        // The row title and count never change, so every update is a template
        // refresh and does not consume one of the five allowed steps.
        val pane = Pane.Builder().addRow(
            Row.Builder()
                .setTitle(carContext.getString(R.string.car_home_state))
                .addText(stateText)
                .setImage(iconFor(carContext, tile.kind), Row.IMAGE_TYPE_ICON)
                .build(),
        )
        if (tile.canTurnOn) pane.addAction(action(R.string.car_home_turn_on, on = true))
        if (tile.canTurnOff) pane.addAction(action(R.string.car_home_turn_off, on = false))
        return PaneTemplate.Builder(pane.build())
            .setTitle(tile.title)
            .setHeaderAction(Action.BACK)
            .build()
    }

    private fun action(label: Int, on: Boolean): Action = Action.Builder()
        .setTitle(carContext.getString(label))
        .setOnClickListener { setPower(on) }
        .build()

    private fun setPower(on: Boolean) {
        if (busy) return
        busy = true
        stateText = carContext.getString(R.string.car_home_sending)
        invalidate()
        lifecycleScope.launch {
            val result = gateway.setPower(tile, on)
            busy = false
            show(result)
            CarToast.makeText(carContext, stateText, CarToast.LENGTH_SHORT).show()
        }
    }

    private fun show(result: CarHomeResult) {
        stateText = CarHomePolicy.stateLine(result.text)
            ?: carContext.getString(if (result.ok) R.string.car_home_done else R.string.car_home_unreachable)
        invalidate()
    }
}

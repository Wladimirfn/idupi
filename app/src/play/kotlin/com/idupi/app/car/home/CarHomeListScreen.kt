package com.idupi.app.car.home

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.versioning.CarAppApiLevels
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.idupi.app.R
import com.idupi.app.data.lan.LanKind
import kotlinx.coroutines.launch

/** Root screen: the owner's ready devices, one tile each. */
class CarHomeListScreen(
    carContext: CarContext,
    private val gateway: CarHomeGateway,
) : Screen(carContext) {

    /** Null while the stored list loads. */
    private var tiles: List<CarHomeTile>? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            // Re-read on every start: the list may have changed on the phone.
            override fun onStart(owner: LifecycleOwner) {
                lifecycleScope.launch {
                    val loaded = gateway.tiles(tileLimit())
                    if (loaded != tiles) {
                        tiles = loaded
                        invalidate()
                    }
                }
            }
        })
    }

    override fun onGetTemplate(): Template {
        val current = tiles
        val title = carContext.getString(R.string.car_home_title)
        if (current != null && current.isEmpty()) {
            return MessageTemplate.Builder(carContext.getString(R.string.car_home_empty))
                .setTitle(title)
                .setHeaderAction(Action.APP_ICON)
                .build()
        }
        val template = GridTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.APP_ICON)
        if (current == null) return template.setLoading(true).build()
        val items = ItemList.Builder()
        current.forEach { tile -> items.addItem(gridItem(tile)) }
        return template.setSingleList(items.build()).build()
    }

    private fun gridItem(tile: CarHomeTile): GridItem {
        val item = GridItem.Builder()
            .setTitle(tile.title)
            .setImage(iconFor(carContext, tile.kind), GridItem.IMAGE_TYPE_ICON)
            .setOnClickListener {
                screenManager.push(CarHomeDeviceScreen(carContext, gateway, tile))
            }
        tile.room?.let(item::setText)
        return item.build()
    }

    private fun tileLimit(): Int =
        if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        } else {
            CarHomePolicy.DEFAULT_TILE_LIMIT
        }
}

/** Monochrome icon tinted by the host, so contrast follows its day/night theme. */
internal fun iconFor(carContext: CarContext, kind: LanKind): CarIcon {
    val resource = when (kind) {
        LanKind.LIGHT -> R.drawable.ic_car_home_light
        LanKind.SWITCH -> R.drawable.ic_car_home_switch
        LanKind.TV, LanKind.PLAYER -> R.drawable.ic_car_home_tv
        else -> R.drawable.ic_car_home_device
    }
    return CarIcon.Builder(IconCompat.createWithResource(carContext, resource))
        .setTint(CarColor.DEFAULT)
        .build()
}

package org.universalcgm.features.health

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.MyFood
import org.universalcgm.core.ui.FirstTimeHint

/**
 * «Моя еда» (owner request 2026-11-30): habitual dishes — «мы ж обычно плюс-минус
 * одинаковую порцию едим и одинаково готовим». Each dish: its usual portion, how it
 * really acts (from measurements), its own chart, «Ем сейчас» to start a measurement and
 * «В калькулятор» to count a dose with its curve.
 */
@Composable
internal fun MyFoodTab(
    vm: MyFoodViewModel,
    unit: GlucoseUnit,
    english: Boolean,
    onUseInCalculator: (MyFood) -> Unit,
    /** The dish's usual portion as a strategy (owner request 2026-12-01). */
    planFor: (FoodResponseAnalyzer.Response) -> MealPlan? = { null },
    planBlocked: String? = null,
    onStartPlan: ((MyFood, MealPlan) -> Unit)? = null,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Reminders are notifications: ask once on Android 13+, start the plan either way.
    var pendingStart by remember { mutableStateOf<Pair<MyFood, MealPlan>?>(null) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingStart?.let { (f, p) -> onStartPlan?.invoke(f, p) }
        pendingStart = null
    }
    val context = LocalContext.current
    fun start(food: MyFood, plan: MealPlan) {
        val needsAsk = android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needsAsk) {
            pendingStart = food to plan
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onStartPlan?.invoke(food, plan)
        }
    }
    var editing by remember { mutableStateOf<MyFood?>(null) }
    var adding by remember { mutableStateOf(false) }
    // Dishes start collapsed — one line each; the open ones survive rotation.
    var expanded by rememberSaveable { mutableStateOf(emptySet<java.util.UUID>()) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FirstTimeHint(
            "my_food",
            if (english) {
                "Add a dish you often eat with its usual portion. To measure it: start in range with no food for 2 h, tap «Eating now», inject as usual (record the shot) and eat nothing else for 5 h. The dish's own curve appears after 5 h; 2–3 measurements make it reliable. The calculator then counts this dish by its measurements."
            } else {
                "Добавьте блюдо, которое часто едите, с обычной порцией. Замер: начните в диапазоне, без еды 2 ч, нажмите «Ем сейчас», уколитесь как обычно (запишите укол) и ничего не ешьте 5 ч. Через 5 ч появится кривая именно этого блюда; 2–3 замера — надёжно. Калькулятор будет считать это блюдо по его замерам."
            },
        )
        if (!state.hasIsf) {
            Note(
                if (english) "Measurements need an ISF to separate the insulin from the food — enter it on the «Calculate» tab."
                else "Чтобы отделить действие инсулина от еды, нужен ФЧИ — введите его на вкладке «Расчёт».",
                MaterialTheme.colorScheme.error,
            )
        }
        OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text(if (english) "Dish" else "Блюдо")
        }
        if (state.foods.isEmpty()) {
            Text(
                if (english) "No dishes yet." else "Блюд пока нет.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        // Many dishes (owner request 2026-12-02): they come sorted by how often they are eaten;
        // past DishOrder.SHOWN a name search narrows the list.
        var query by rememberSaveable { mutableStateOf("") }
        if (state.foods.size > org.universalcgm.core.model.DishOrder.SHOWN) DishSearchField(query, { query = it }, state.foods.size, english)
        val shown = if (query.isBlank()) state.foods else state.foods.filter { org.universalcgm.core.model.DishOrder.matches(it.food, query) }
        if (query.isNotBlank() && shown.isEmpty()) {
            Text(if (english) "Nothing found." else "Ничего не найдено.", style = MaterialTheme.typography.bodyMedium)
        }
        shown.forEach { response ->
            val plan = if (onStartPlan != null) planFor(response) else null
            MyFoodCard(
                response = response,
                isfMgDl = state.isfMgDl,
                unit = unit,
                english = english,
                onEatNow = { vm.eatNow(response.food) },
                onEdit = { editing = response.food },
                onUseInCalculator = { onUseInCalculator(response.food) },
                plan = plan,
                planBlocked = planBlocked,
                onStartPlan = plan?.let { p -> { start(response.food, p) } },
                expanded = response.food.id in expanded,
                onToggle = { expanded = if (response.food.id in expanded) expanded - response.food.id else expanded + response.food.id },
            )
        }
    }
    if (adding || editing != null) {
        val initial = editing
        MyFoodDialog(
            initial = initial,
            english = english,
            onSave = { food ->
                vm.save(food, initial?.name)
                adding = false
                editing = null
            },
            onDelete = initial?.let { f -> { vm.delete(f.id); editing = null } },
            onDismiss = { adding = false; editing = null },
        )
    }
}

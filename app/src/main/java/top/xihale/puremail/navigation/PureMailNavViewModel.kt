package top.xihale.puremail.navigation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Activity-scoped [ViewModel] that retains [PureMailBackStackController] and all per-route
 * [RouteViewModelStoreOwner] instances across configuration changes, and serializes the
 * active [Route] hierarchy into [SavedStateHandle] for process-death restoration.
 */
internal class PureMailNavViewModel(
    private val savedStateHandle: SavedStateHandle,
    initialRoute: Route,
) : ViewModel() {
    val controller: PureMailBackStackController

    init {
        val restoredRoutes = restoreRoutes(savedStateHandle) ?: listOf(initialRoute)
        controller =
            PureMailBackStackController(
                initialRoutes = restoredRoutes,
                onStackChanged = ::persistRoutes,
            )
        persistRoutes(restoredRoutes)
    }

    private fun persistRoutes(routes: List<Route>) {
        savedStateHandle[KEY_BACK_STACK] = encodeRoutes(routes)
    }

    override fun onCleared() {
        controller.clearAll()
    }

    companion object {
        internal const val KEY_BACK_STACK = "puremail_nav_back_stack"

        private val routeListSerializer = ListSerializer(Route.serializer())
        private val json =
            Json {
                ignoreUnknownKeys = true
            }

        internal fun encodeRoutes(routes: List<Route>): String = json.encodeToString(routeListSerializer, routes)

        internal fun decodeRoutes(raw: String): List<Route>? =
            runCatching { json.decodeFromString(routeListSerializer, raw) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }

        private fun restoreRoutes(savedStateHandle: SavedStateHandle): List<Route>? = savedStateHandle.get<String>(KEY_BACK_STACK)?.let(::decodeRoutes)

        fun factory(initialRouteProvider: () -> Route): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(
                    modelClass: Class<T>,
                    extras: CreationExtras,
                ): T {
                    require(modelClass.isAssignableFrom(PureMailNavViewModel::class.java)) {
                        "Unsupported ViewModel class: ${modelClass.name}"
                    }
                    val savedStateHandle = extras.createSavedStateHandle()
                    return PureMailNavViewModel(
                        savedStateHandle = savedStateHandle,
                        initialRoute = initialRouteProvider(),
                    ) as T
                }
            }
    }
}

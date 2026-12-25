package top.xihale.puremail.navigation

import androidx.lifecycle.SAVED_STATE_REGISTRY_OWNER_KEY
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RouteViewModelStoreOwnerTest {
    @Test
    fun `supports createSavedStateHandle when provided as both owners`() {
        val owner = RouteViewModelStoreOwner()
        owner.ensureSavedStateInitialized()
        try {
            val extras =
                MutableCreationExtras().apply {
                    set(SAVED_STATE_REGISTRY_OWNER_KEY, owner)
                    set(VIEW_MODEL_STORE_OWNER_KEY, owner)
                }
            val factory =
                viewModelFactory {
                    initializer { SavedStateHandleViewModel(createSavedStateHandle()) }
                }
            val vm = ViewModelProvider.create(owner, factory, extras)[SavedStateHandleViewModel::class.java]
            vm.savedStateHandle["key"] = "value"
            assertEquals("value", vm.savedStateHandle.get<String>("key"))
        } finally {
            owner.clear()
        }
    }

    private class SavedStateHandleViewModel(
        val savedStateHandle: SavedStateHandle,
    ) : ViewModel()
}

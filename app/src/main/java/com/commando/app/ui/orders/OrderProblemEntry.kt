package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.R
import com.commando.app.data.repository.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Read and submission state is destroyed with its authenticated navigation entry. */
class OrderProblemViewModel(
    private val orderId: String,
    private val repository: OrderProblemRepository,
    private val identity: () -> String?,
    sessions: Flow<String?>,
    private val online: StateFlow<Boolean>,
) : ViewModel() {
  private val user = identity()
  private var ended = user == null
  private val refresh = MutableStateFlow(0)
  private val mutable = MutableStateFlow(ProblemState())
  val state = mutable.asStateFlow()

  init {
    viewModelScope.launch {
      sessions.collect {
        if (it != user) {
          ended = true
          mutable.value = ProblemState()
        }
      }
    }
    viewModelScope.launch {
      online
          .combine(refresh) { connected, _ -> connected }
          .collectLatest { connected ->
            mutable.value = state.value.copy(ready = false)
            if (connected && valid())
                repository.observe(orderId).collect { result ->
                  if (valid())
                      mutable.value =
                          when (result) {
                            is OrderResult.Success ->
                                state.value.copy(
                                    report = result.data,
                                    ready = true,
                                    failed = result.data == null && state.value.failed,
                                )
                            is OrderResult.Error -> ProblemState(failed = true)
                          }
                }
          }
    }
  }

  private fun valid() = !ended && identity() == user

  fun retry() {
    if (valid()) refresh.value++
  }

  fun report(type: ProblemType, description: String) {
    if (
        !valid() ||
            !online.value ||
            !state.value.ready ||
            state.value.busy ||
            state.value.report != null ||
            description.isBlank() ||
            description.length > 500
    )
        return
    mutable.value = state.value.copy(busy = true)
    viewModelScope.launch {
      val success =
          try {
            repository.report(orderId, type, description) is OrderResult.Success
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            false
          }
      if (valid()) {
        mutable.value = state.value.copy(busy = false, failed = !success)
        retry()
      }
    }
  }
}

data class ProblemState(
    val report: OrderProblem? = null,
    val ready: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
)

/** Both participants can inspect the reference; submission never claims an automatic refund. */
@Composable
fun OrderProblemPanel(
    state: ProblemState,
    eligible: Boolean,
    onReport: (ProblemType, String) -> Unit,
    onRetry: () -> Unit,
) {
  var description by rememberSaveable { mutableStateOf("") }
  var selected by rememberSaveable { mutableStateOf(ProblemType.MISSING_ITEMS) }
  val labels = listOf(R.string.problem_missing, R.string.problem_no_show, R.string.problem_other)
  Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(stringResource(R.string.problem_title), style = MaterialTheme.typography.titleMedium)
      state.report?.let {
        Text(stringResource(R.string.problem_reference, it.reference))
        Text(it.description)
        Text(stringResource(if (it.resolved) R.string.problem_resolved else R.string.problem_open))
      }
          ?: if (eligible) {
            ProblemType.entries.forEach { type ->
              TextButton(onClick = { selected = type }, enabled = !state.busy) {
                Text((if (selected == type) "✓ " else "") + stringResource(labels[type.ordinal]))
              }
            }
            OutlinedTextField(
                description,
                { if (it.length <= 500) description = it },
                label = { Text(stringResource(R.string.problem_description)) },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().testTag(OrderProblemTestTags.DESCRIPTION),
            )
            Button(
                onClick = { onReport(selected, description) },
                enabled = state.ready && !state.busy && description.isNotBlank(),
                modifier = Modifier.testTag(OrderProblemTestTags.SUBMIT),
            ) {
              Text(stringResource(R.string.problem_send))
            }
          } else Unit
      if (state.failed) Text(stringResource(R.string.problem_error))
      if (state.failed || !state.ready)
          TextButton(onRetry) { Text(stringResource(R.string.delivery_retry)) }
    }
  }
}

object OrderProblemTestTags {
  const val DESCRIPTION = "order_problem_description"
  const val SUBMIT = "order_problem_submit"
}

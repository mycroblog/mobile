package dev.mycroblog.core.api.client

import dev.mycroblog.core.api.models.CreateStatusRequest
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusContext
import io.ktor.client.HttpClient
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.`get`
import io.ktor.client.request.`header`
import io.ktor.client.request.headers
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.serialization.ContentConvertException
import java.util.UUID
import kotlin.String
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException

public class StatusesClient(
  private val httpClient: HttpClient,
) {
  /**
   * Post a status
   * Posts a status as the authenticated user (201). Retrying with the same `Idempotency-Key`
   * returns the status posted with it, before the post rate limit and the other checks of
   * a new post (a 409 when that status is deleted). Attached media must be the user's own uploads that
   * finished processing (422 otherwise). A status with a `poll` attaches no media, and a
   * poll outside the limits of `PollInput` is a 422.
   * A user whose account moved gets a 403 `/api/v1/problems/account-moved`.
   * When the server's automated review refuses the post, nothing is posted and the answer is a
   * 422 `/api/v1/problems/status-rejected` with fixed text and the decision the user may appeal.
   * On a one-person server (`Instance.single_user`) the visibility `local` is a 422, and
   * `CredentialAccount.posting_limits` leaves it out.
   *
   *
   * Parameters:
   * 	 @param createStatusRequest 
   * 	 @param idempotencyKey A key the client chooses per request, which makes the request safe to send again. Within
   * 24 hours, a request with a key that the same sign-in of the user in the same client (an
   * anonymous client: the same address) already sent to the operation gets the first answer
   * again instead of being carried out again. The same key with another request (another
   * path, query, or body) is a 422 `/api/v1/problems/idempotency-key-reused`, and a repeat
   * while the first request is still being carried out is a 409
   * `/api/v1/problems/idempotency-key-in-use` with a `Retry-After` of a second. Only an answer below 400 is kept: after a 4xx
   * or 5xx the key is free, so a request sent again with it is carried out. A key longer than
   * 256 characters, or one that is not UTF-8 without U+0000, is a 422.
   *
   * Returns:
   * 	[NetworkResult.Success] with [dev.mycroblog.core.api.models.Status] if the request was successful.
   * 	[NetworkResult.Failure] with a [NetworkError] if the request failed.
   */
  public suspend fun createStatus(
    createStatusRequest: CreateStatusRequest,
    idempotencyKey: String? = null,
    apiConfiguration: ApiConfiguration = ApiConfiguration(),
  ): NetworkResult<Status> {
    val basePath = apiConfiguration.basePath.trimEnd('/')
    val url = basePath + """/statuses"""

    return try {
      val response = httpClient.post(url) {
        `header`("Accept", "application/json")
        `header`("Content-Type", "application/json")
        setBody(createStatusRequest)
        `header`("Idempotency-Key", idempotencyKey)
        headers {
          apiConfiguration.customHeaders.forEach { (name, value) ->
            remove(name)
            append(name, value)
          }
        }
      }

      if (response.status.isSuccess()) {
        NetworkResult.Success(response.body())
      } else {
        val errorBody = response.bodyAsText().ifBlank { null }
        NetworkResult.Failure(NetworkError.Http(statusCode = response.status.value, statusDescription = response.status.description, body = errorBody))
      }
    } catch (e: ResponseException) {
      val status = e.response.status
      val body = runCatching { e.response.bodyAsText() }.getOrNull()?.ifBlank { null }
      NetworkResult.Failure(NetworkError.Http(status.value, status.description, body))
    } catch (e: IOException) {
      NetworkResult.Failure(NetworkError.Network(e))
    } catch (e: ContentConvertException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: NoTransformationFoundException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      NetworkResult.Failure(NetworkError.Unknown(e))
    }
  }

  /**
   * Get a status
   * A status that the viewer may not see is a 404, the same as a missing one. An article comes
   * with its body in `content`. A post of the board of an event (`listEventBoard`) is seen only
   * by the users who read the board.
   *
   *
   * Parameters:
   * 	 @param id The ID of the status.
   *
   * Returns:
   * 	[NetworkResult.Success] with [dev.mycroblog.core.api.models.Status] if the request was successful.
   * 	[NetworkResult.Failure] with a [NetworkError] if the request failed.
   */
  public suspend fun getStatus(id: UUID, apiConfiguration: ApiConfiguration = ApiConfiguration()): NetworkResult<Status> {
    val basePath = apiConfiguration.basePath.trimEnd('/')
    val url = basePath + """/statuses/${id}"""

    return try {
      val response = httpClient.`get`(url) {
        `header`("Accept", "application/json")
        headers {
          apiConfiguration.customHeaders.forEach { (name, value) ->
            remove(name)
            append(name, value)
          }
        }
      }

      if (response.status.isSuccess()) {
        NetworkResult.Success(response.body())
      } else {
        val errorBody = response.bodyAsText().ifBlank { null }
        NetworkResult.Failure(NetworkError.Http(statusCode = response.status.value, statusDescription = response.status.description, body = errorBody))
      }
    } catch (e: ResponseException) {
      val status = e.response.status
      val body = runCatching { e.response.bodyAsText() }.getOrNull()?.ifBlank { null }
      NetworkResult.Failure(NetworkError.Http(status.value, status.description, body))
    } catch (e: IOException) {
      NetworkResult.Failure(NetworkError.Network(e))
    } catch (e: ContentConvertException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: NoTransformationFoundException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      NetworkResult.Failure(NetworkError.Unknown(e))
    }
  }

  /**
   * Get the thread around a status
   * The ancestors and descendants of a status that the viewer may see. A status that the
   * viewer may not see is a 404, the same as a missing one. For a remote status, any request,
   * an anonymous one included, may start fetching the rest of its thread from other servers;
   * a thread is fetched once at a time, 20 levels deep and at most 100 documents, so the
   * answer may grow on a later request.
   *
   *
   * Parameters:
   * 	 @param id The ID of the status.
   *
   * Returns:
   * 	[NetworkResult.Success] with [dev.mycroblog.core.api.models.StatusContext] if the request was successful.
   * 	[NetworkResult.Failure] with a [NetworkError] if the request failed.
   */
  public suspend fun getStatusContext(id: UUID, apiConfiguration: ApiConfiguration = ApiConfiguration()): NetworkResult<StatusContext> {
    val basePath = apiConfiguration.basePath.trimEnd('/')
    val url = basePath + """/statuses/${id}/context"""

    return try {
      val response = httpClient.`get`(url) {
        `header`("Accept", "application/json")
        headers {
          apiConfiguration.customHeaders.forEach { (name, value) ->
            remove(name)
            append(name, value)
          }
        }
      }

      if (response.status.isSuccess()) {
        NetworkResult.Success(response.body())
      } else {
        val errorBody = response.bodyAsText().ifBlank { null }
        NetworkResult.Failure(NetworkError.Http(statusCode = response.status.value, statusDescription = response.status.description, body = errorBody))
      }
    } catch (e: ResponseException) {
      val status = e.response.status
      val body = runCatching { e.response.bodyAsText() }.getOrNull()?.ifBlank { null }
      NetworkResult.Failure(NetworkError.Http(status.value, status.description, body))
    } catch (e: IOException) {
      NetworkResult.Failure(NetworkError.Network(e))
    } catch (e: ContentConvertException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: NoTransformationFoundException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      NetworkResult.Failure(NetworkError.Unknown(e))
    }
  }
}

package com.dongchyeon.chat.server.room

import com.dongchyeon.chat.shared.ApiPaths
import com.dongchyeon.chat.shared.auth.LoginRequest
import com.dongchyeon.chat.shared.auth.LogoutRequest
import com.dongchyeon.chat.shared.auth.RefreshRequest
import com.dongchyeon.chat.shared.auth.SignupRequest
import com.dongchyeon.chat.shared.auth.TokenResponse
import com.dongchyeon.chat.shared.auth.UserResponse
import com.dongchyeon.chat.shared.error.ErrorCode
import com.dongchyeon.chat.shared.error.ErrorResponse
import com.dongchyeon.chat.shared.room.CreateDirectRoomRequest
import com.dongchyeon.chat.shared.room.CreateGroupRoomRequest
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import kotlin.test.assertEquals

data class TestUser(val id: Long, val accessToken: String, val email: String)

// 채팅방 테스트가 함께 쓰는 HTTP 호출. 실제 서버(RANDOM_PORT)에 요청한다
class RoomTestClient(private val port: Int) {
    private val client = HttpClient.newHttpClient()

    fun newUser(nickname: String = "tester"): TestUser {
        val email = "room-${UUID.randomUUID()}@test.com"
        val user = Json.decodeFromString<UserResponse>(post(ApiPaths.SIGNUP, SignupRequest(email, PASSWORD, nickname)).body())
        val tokens = Json.decodeFromString<TokenResponse>(post(ApiPaths.LOGIN, LoginRequest(email, PASSWORD, "phone")).body())
        return TestUser(user.id, tokens.accessToken, email)
    }

    // 같은 사용자가 다른 기기로 로그인한다. 그 기기의 Access Token을 돌려준다
    fun login(user: TestUser, deviceId: String): String =
        Json.decodeFromString<TokenResponse>(post(ApiPaths.LOGIN, LoginRequest(user.email, PASSWORD, deviceId)).body()).accessToken

    fun logout(accessToken: String, deviceId: String) = post(ApiPaths.LOGOUT, LogoutRequest(deviceId), accessToken)

    // 로그인 Access Token과 그 Refresh Token으로 재발급한 Access Token
    fun loginAndRefresh(deviceId: String): Pair<String, String> {
        val email = "room-${UUID.randomUUID()}@test.com"
        post(ApiPaths.SIGNUP, SignupRequest(email, PASSWORD, "tester"))
        val login = Json.decodeFromString<TokenResponse>(post(ApiPaths.LOGIN, LoginRequest(email, PASSWORD, deviceId)).body())
        val refreshed = Json.decodeFromString<TokenResponse>(post(ApiPaths.REFRESH, RefreshRequest(login.refreshToken)).body())
        return login.accessToken to refreshed.accessToken
    }

    fun createDirect(user: TestUser, targetUserId: Long) =
        post(ApiPaths.DIRECT_ROOMS, CreateDirectRoomRequest(targetUserId), user.accessToken)

    fun createGroup(user: TestUser, name: String) =
        post(ApiPaths.GROUP_ROOMS, CreateGroupRoomRequest(name), user.accessToken)

    fun join(user: TestUser, roomId: Long) = send(ApiPaths.roomJoin(roomId), "", user.accessToken)

    fun leave(user: TestUser, roomId: Long) = send(ApiPaths.roomLeave(roomId), "", user.accessToken)

    fun myRooms(user: TestUser, cursor: String? = null, size: Int? = null): HttpResponse<String> {
        val query = listOfNotNull(
            cursor?.let { "cursor=${URLEncoder.encode(it, Charsets.UTF_8)}" },
            size?.let { "size=$it" },
        ).joinToString("&")
        val path = if (query.isEmpty()) ApiPaths.MY_ROOMS else "${ApiPaths.MY_ROOMS}?$query"
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Authorization", "Bearer ${user.accessToken}")
            .GET()
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }

    fun history(user: TestUser, roomId: Long, cursor: String? = null, after: Long? = null, size: Int? = null): HttpResponse<String> {
        val query = listOfNotNull(
            cursor?.let { "cursor=${URLEncoder.encode(it, Charsets.UTF_8)}" },
            after?.let { "after=$it" },
            size?.let { "size=$it" },
        ).joinToString("&")
        val base = ApiPaths.roomMessages(roomId)
        val path = if (query.isEmpty()) base else "$base?$query"
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Authorization", "Bearer ${user.accessToken}")
            .GET()
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }

    fun readPositions(user: TestUser, roomId: Long): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port${ApiPaths.roomReadPositions(roomId)}"))
            .header("Authorization", "Bearer ${user.accessToken}")
            .GET()
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }

    fun assertError(response: HttpResponse<String>, status: Int, code: ErrorCode) {
        assertEquals(status, response.statusCode(), response.body())
        assertEquals(code, Json.decodeFromString<ErrorResponse>(response.body()).code)
    }

    private inline fun <reified T> post(path: String, body: T, accessToken: String? = null) =
        send(path, Json.encodeToString(body), accessToken)

    private fun send(path: String, body: String, accessToken: String?): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Content-Type", "application/json")
            .apply { if (accessToken != null) header("Authorization", "Bearer $accessToken") }
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }

    companion object {
        private const val PASSWORD = "Passw0rd!123"
    }
}

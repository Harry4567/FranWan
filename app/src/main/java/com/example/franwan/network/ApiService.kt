package com.example.franwan.network

import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST

data class LoginRequest(
    @SerializedName("action") val action: String,
    @SerializedName("email") val email: String,
    @SerializedName("password") val password: String? = null,
    @SerializedName("code") val code: String? = null
)

data class LoginResponse(
    @SerializedName("success") val success: Boolean,
    @SerializedName("message") val message: String,
    @SerializedName("step") val step: String? = null,
    @SerializedName("token") val token: String? = null,
    @SerializedName("user") val user: UserData? = null
)

data class UserData(
    @SerializedName("id") val id: Int,
    @SerializedName("email") val email: String,
    @SerializedName("username") val username: String
)

interface ApiService {
    // CORRECTION : Comme ton URL de base inclut déjà "/api", on met juste le chemin restant
    @POST("auth/login.php")
    suspend fun login(@Body request: LoginRequest): Response<LoginResponse>

    @GET("auth/me")
    suspend fun me(@Header("Authorization") bearerToken: String): Response<LoginResponse>
}
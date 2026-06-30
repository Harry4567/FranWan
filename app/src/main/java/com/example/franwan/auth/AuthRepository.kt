package com.example.franwan.auth

import android.util.Log
import com.example.franwan.network.LoginRequest
import com.example.franwan.network.LoginResponse
import com.example.franwan.network.NetworkModule

class AuthRepository(private val sessionManager: SessionManager) {

    // Mis à jour pour accepter l'action (request_otp / verify_otp) et le code optionnel
    suspend fun login(
        action: String,
        email: String,
        password: String? = null,
        code: String? = null
    ): Result<LoginResponse> {
        return try {
            val response = NetworkModule.api.login(LoginRequest(action, email, password, code))
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    if (body.success) {
                        // On ne sauvegarde le token et l'utilisateur que si la connexion finale réussit (Étape 2)
                        body.token?.let { sessionManager.saveAuthToken(it) }
                        body.user?.username?.let { sessionManager.saveUserDisplayName(it) }
                    }
                    Result.success(body)
                } else {
                    Result.failure(IllegalStateException("Réponse vide"))
                }
            } else {
                Log.e("AuthRepository", "Login HTTP error: ${response.code()}, body: ${response.errorBody()?.string()}")
                Result.failure(IllegalStateException("Erreur ${response.code()}"))
            }
        } catch (e: Exception) {
            Log.e("AuthRepository", "Login error: ${e.message}", e)
            Result.failure(e)
        }
    }

    suspend fun refreshProfile(): Result<Unit> {
        val token = sessionManager.getAuthToken() ?: return Result.failure(IllegalStateException("Non authentifié"))
        return try {
            val response = NetworkModule.api.me("Bearer $token")
            if (response.isSuccessful) {
                response.body()?.user?.username?.let { sessionManager.saveUserDisplayName(it) }
                Result.success(Unit)
            } else {
                Log.e("AuthRepository", "Me HTTP error: ${response.code()}, body: ${response.errorBody()?.string()}")
                Result.failure(IllegalStateException("Erreur ${response.code()}"))
            }
        } catch (e: Exception) {
            Log.e("AuthRepository", "Me error: ${e.message}", e)
            Result.failure(e)
        }
    }
}
package org.example.service;

import org.example.entity.RefreshToken;
import org.example.entity.Role;
import org.example.entity.User;
import org.example.group.SigninRequest;
import org.example.group.SigninResponse;
import org.example.group.SignupRequest;
import org.example.group.RefreshTokenRequest;
import org.example.group.TokenRefreshResponse;
import org.example.security.JwtUtil;
import org.example.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@Transactional
@RequiredArgsConstructor
public class AuthService {
    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private RefreshTokenService refreshTokenService;

    @Value("${google.client.id:}")
    private String googleClientId;

    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build();

    private final ObjectMapper objectMapper = new ObjectMapper();



    public String register(SignupRequest signupRequest){
        System.out.println("REGISTER METHOD HIT");

        if(userRepository.existsByEmail(signupRequest.getEmail())){
            System.out.println("EMAIL ALREADY EXISTS");
            return "Email already registered";
        }

        if(!signupRequest.getPassword().equals(signupRequest.getConfirmPassword())){
            System.out.println("PASSWORD MISMATCH");
            return "Passwords don't match";
        }

        User user = new User();
        user.setFullName(signupRequest.getFullName());
        user.setEmail(signupRequest.getEmail());
        user.setPassword(passwordEncoder.encode(signupRequest.getPassword()));
        user.setRole(Role.ROLE_USER); // Default all signups to ROLE_USER

        System.out.println("Saving user to DB: " + user.getEmail() + " with role: " + user.getRole());
        userRepository.save(user);

        return "User registered successfully!";
    }
    public SigninResponse login(SigninRequest request){
        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(()-> new RuntimeException("User Not found"));

        if(!passwordEncoder.matches(request.getPassword(),user.getPassword())){
            throw new RuntimeException("Invalid credentials");
        }

        String accessToken = jwtUtil.generateToken(user.getEmail(), user.getFullName(), user.getRole().toString());
        String refreshToken = refreshTokenService.createRefreshToken(user.getEmail()).getToken();
        
        return new SigninResponse(accessToken, refreshToken, "Bearer");
    }

    public SigninResponse googleLogin(String idToken) {
        if (idToken == null || idToken.isBlank()) {
            throw new RuntimeException("Google ID token is required");
        }

        JsonNode payload = verifyGoogleIdToken(idToken);
        String email = payload.path("email").asText("");
        boolean emailVerified = "true".equalsIgnoreCase(payload.path("email_verified").asText(""))
                || payload.path("email_verified").asBoolean(false);

        if (email.isBlank() || !emailVerified) {
            throw new RuntimeException("Google account email is not verified");
        }

        if (googleClientId != null && !googleClientId.isBlank()) {
            String aud = payload.path("aud").asText("");
            if (!googleClientId.trim().equals(aud)) {
                throw new RuntimeException("Google token audience mismatch");
            }
        }

        String fullName = payload.path("name").asText("");
        if (fullName.isBlank()) {
            fullName = email.substring(0, email.indexOf('@'));
        }

        String resolvedName = fullName;
        User user = userRepository.findByEmail(email).orElseGet(() -> {
            User newUser = new User();
            newUser.setEmail(email);
            newUser.setFullName(resolvedName);
            // Random unguessable password so @NotBlank constraint holds for OAuth users
            newUser.setPassword(passwordEncoder.encode(UUID.randomUUID() + "-" + UUID.randomUUID()));
            newUser.setRole(Role.ROLE_USER);
            return userRepository.save(newUser);
        });

        String accessToken = jwtUtil.generateToken(user.getEmail(), user.getFullName(), user.getRole().toString());
        String refreshToken = refreshTokenService.createRefreshToken(user.getEmail()).getToken();
        return new SigninResponse(accessToken, refreshToken, "Bearer");
    }

    private JsonNode verifyGoogleIdToken(String idToken) {
        String encoded = URLEncoder.encode(idToken.trim(), StandardCharsets.UTF_8);
        Request request = new Request.Builder()
                .url("https://oauth2.googleapis.com/tokeninfo?id_token=" + encoded)
                .get()
                .build();

        try (Response response = httpClient.newCall(request).execute()) {
            String body = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful() || body.isBlank()) {
                throw new RuntimeException("Invalid Google ID token");
            }
            return objectMapper.readTree(body);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to verify Google token: " + e.getMessage(), e);
        }
    }

    public TokenRefreshResponse refreshToken(RefreshTokenRequest request) {
        String requestRefreshToken = request.getRefreshToken();

        return refreshTokenService.findByToken(requestRefreshToken)
                .map(refreshTokenService::verifyExpiration)
                .map(RefreshToken::getUser)
                .map(user -> {
                    String token = jwtUtil.generateToken(user.getEmail(), user.getFullName(), user.getRole().toString());
                    String newRefreshToken = refreshTokenService.createRefreshToken(user.getEmail()).getToken();
                    return new TokenRefreshResponse(token, newRefreshToken, "Bearer");
                })
                .orElseThrow(() -> new RuntimeException("Refresh token is not in database!"));
    }

    public String logout(String userEmail) {
        refreshTokenService.deleteByUser(userEmail);
        return "Logout successful";
    }


    public String getEmailFromToken(String token) {
        return jwtUtil.extractEmail(token);
    }


    public String getFullName(String email){
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new RuntimeException("User Not found"+email));
        return user.getFullName();

    }

    // New method to fetch fullName from token
    public String getFullNameFromToken(String token) {
        String fullName = jwtUtil.extractFullName(token);
        System.out.println("Fetched fullName from token: " + fullName); // Add logging
        return fullName;
//        return jwtUtil.extractFullName(token);
    }

    // New method to fetch role from token
    public String getRoleFromToken(String token) {
        return jwtUtil.extractRole(token);
    }

    // New method to check if user is admin
    public boolean isAdmin(String token) {
        String role = getRoleFromToken(token);
        return "ROLE_ADMIN".equals(role);
    }

    // New method to check if user is admin by email
    public boolean isAdminByEmail(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new RuntimeException("User not found: " + email));
        return user.getRole().toString().equals("ROLE_ADMIN");
    }
}

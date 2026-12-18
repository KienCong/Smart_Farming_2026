package com.example.demo.besync.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.database.FirebaseDatabase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import java.io.FileInputStream;
import java.nio.file.Files;
import java.nio.file.Path;

@Configuration
@EnableConfigurationProperties(BeSyncProperties.class)
public class FirebaseAdminConfig {
    @Bean
    @ConditionalOnProperty(prefix = "app.be-sync", name = "firebase-database-url")
    public FirebaseDatabase firebaseDatabase(BeSyncProperties properties) throws Exception {
        String url = properties.getFirebaseDatabaseUrl();
        String credentialsPath = properties.getServiceAccountPath();
        if (url == null || url.isBlank() || credentialsPath == null || credentialsPath.isBlank()) return null;
        Path path = Path.of(credentialsPath);
        if (!Files.isRegularFile(path)) return null;
        FirebaseApp app = FirebaseApp.getApps().stream().filter(a -> "cassava-be-sync".equals(a.getName())).findFirst()
                .orElseGet(() -> {
                    try (FileInputStream in = new FileInputStream(path.toFile())) {
                        FirebaseOptions options = FirebaseOptions.builder()
                                .setCredentials(GoogleCredentials.fromStream(in))
                                .setDatabaseUrl(url).build();
                        return FirebaseApp.initializeApp(options, "cassava-be-sync");
                    } catch (Exception e) { throw new IllegalStateException("Cannot initialize Firebase Admin", e); }
                });
        return FirebaseDatabase.getInstance(app);
    }
}

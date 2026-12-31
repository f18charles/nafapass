package ticketing.identity.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "identity")
public class IdentityProperties {
    private String issuer = "nafapass-identity";
    private String rabbitmqUrl = "amqp://guest:guest@localhost:5672/%2f";
    private String rabbitmqExchange = ".events";
    private long outboxPollMs = 500;
    private Jwt jwt = new Jwt();
    private Password password = new Password();
    private Otp otp = new Otp();
    private Duration resetTokenTtl = Duration.ofMinutes(15);
    private Duration emailVerificationTtl = Duration.ofHours(24);

    public String getIssuer() { return issuer; }
    public void setIssuer(String issuer) { this.issuer = issuer; }
    public String getRabbitmqUrl() { return rabbitmqUrl; }
    public void setRabbitmqUrl(String rabbitmqUrl) { this.rabbitmqUrl = rabbitmqUrl; }
    public String getRabbitmqExchange() { return rabbitmqExchange; }
    public void setRabbitmqExchange(String rabbitmqExchange) { this.rabbitmqExchange = rabbitmqExchange; }
    public long getOutboxPollMs() { return outboxPollMs; }
    public void setOutboxPollMs(long outboxPollMs) { this.outboxPollMs = outboxPollMs; }
    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }
    public Password getPassword() { return password; }
    public void setPassword(Password password) { this.password = password; }
    public Otp getOtp() { return otp; }
    public void setOtp(Otp otp) { this.otp = otp; }
    public Duration getResetTokenTtl() { return resetTokenTtl; }
    public void setResetTokenTtl(Duration resetTokenTtl) { this.resetTokenTtl = resetTokenTtl; }
    public Duration getEmailVerificationTtl() { return emailVerificationTtl; }
    public void setEmailVerificationTtl(Duration emailVerificationTtl) { this.emailVerificationTtl = emailVerificationTtl; }

    public static class Jwt {
        private String currentPrivateKeyPem = "";
        private String currentPrivateKeyFile = "";
        private List<String> previousPublicKeyPems = new ArrayList<>();
        private List<String> previousPublicKeyFiles = new ArrayList<>();
        private Duration sessionTtl = Duration.ofMinutes(15);
        private Duration guestTtl = Duration.ofMinutes(15);

        public String getCurrentPrivateKeyPem() { return currentPrivateKeyPem; }
        public void setCurrentPrivateKeyPem(String currentPrivateKeyPem) { this.currentPrivateKeyPem = currentPrivateKeyPem; }
        public String getCurrentPrivateKeyFile() { return currentPrivateKeyFile; }
        public void setCurrentPrivateKeyFile(String currentPrivateKeyFile) { this.currentPrivateKeyFile = currentPrivateKeyFile; }
        public List<String> getPreviousPublicKeyPems() { return previousPublicKeyPems; }
        public void setPreviousPublicKeyPems(List<String> previousPublicKeyPems) { this.previousPublicKeyPems = previousPublicKeyPems; }
        public List<String> getPreviousPublicKeyFiles() { return previousPublicKeyFiles; }
        public void setPreviousPublicKeyFiles(List<String> previousPublicKeyFiles) { this.previousPublicKeyFiles = previousPublicKeyFiles; }
        public Duration getSessionTtl() { return sessionTtl; }
        public void setSessionTtl(Duration sessionTtl) { this.sessionTtl = sessionTtl; }
        public Duration getGuestTtl() { return guestTtl; }
        public void setGuestTtl(Duration guestTtl) { this.guestTtl = guestTtl; }
    }

    public static class Password {
        private int bcryptStrength = 12;
        public int getBcryptStrength() { return bcryptStrength; }
        public void setBcryptStrength(int bcryptStrength) { this.bcryptStrength = bcryptStrength; }
    }

    public static class Otp {
        private Duration ttl = Duration.ofMinutes(5);
        private int maxAttempts = 3;
        private int phoneLimit = 5;
        private Duration phoneWindow = Duration.ofMinutes(10);
        private int ipLimit = 20;
        private Duration ipWindow = Duration.ofMinutes(10);
        private int spendCap = 200;
        private Duration spendWindow = Duration.ofHours(24);

        public Duration getTtl() { return ttl; }
        public void setTtl(Duration ttl) { this.ttl = ttl; }
        public int getMaxAttempts() { return maxAttempts; }
        public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
        public int getPhoneLimit() { return phoneLimit; }
        public void setPhoneLimit(int phoneLimit) { this.phoneLimit = phoneLimit; }
        public Duration getPhoneWindow() { return phoneWindow; }
        public void setPhoneWindow(Duration phoneWindow) { this.phoneWindow = phoneWindow; }
        public int getIpLimit() { return ipLimit; }
        public void setIpLimit(int ipLimit) { this.ipLimit = ipLimit; }
        public Duration getIpWindow() { return ipWindow; }
        public void setIpWindow(Duration ipWindow) { this.ipWindow = ipWindow; }
        public int getSpendCap() { return spendCap; }
        public void setSpendCap(int spendCap) { this.spendCap = spendCap; }
        public Duration getSpendWindow() { return spendWindow; }
        public void setSpendWindow(Duration spendWindow) { this.spendWindow = spendWindow; }
    }
}

package pe.gob.mtc.wallet.diagnostics.deployment;

import java.io.InputStream;
import java.time.Instant;
import java.util.*;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

/** Invoked after environment preparation, before application beans and listeners start. */
public final class MtcDeploymentInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext>, Ordered {
    private static final String COMPONENT = "mcs-wallet-diagnostics";
    @Override public int getOrder() { return Ordered.LOWEST_PRECEDENCE; }
    static Properties identity() {
        Properties p = new Properties();
        try (InputStream in = MtcDeploymentInitializer.class.getResourceAsStream("/META-INF/mtc-build-identity.properties")) {
            if (in != null) p.load(in);
        } catch (Exception ignored) { return new Properties(); }
        return p;
    }
    static boolean committed(Properties p) {
        return COMPONENT.equals(p.getProperty("component")) && "COMMITTED".equals(p.getProperty("status")) &&
            p.getProperty("revision", "").matches("[0-9a-f]{40}") &&
            p.getProperty("release", "").matches("RC[0-9]+(?:[.-][A-Za-z0-9]+)*") &&
            p.getProperty("version", "").matches("[0-9A-Za-z.+-]{1,60}") && validTime(p.getProperty("builtAt"));
    }
    private static boolean validTime(String s) { try { Instant.parse(s); return true; } catch (Exception e) { return false; } }
    static String readFlag(Environment env, String key) {
        try { return env.getProperty(key); } catch (RuntimeException e) { return "INVALID"; }
    }
    @Override public void initialize(ConfigurableApplicationContext context) {
        Environment env = context.getEnvironment();
        Properties p = identity();
        boolean committed = committed(p);
        boolean candidate = COMPONENT.equals(p.getProperty("component")) && "CANDIDATE".equals(p.getProperty("status")) &&
            p.getProperty("baseRevision", "").matches("[0-9a-f]{40}") && p.getProperty("sourceSha256", "").matches("[0-9a-f]{64}") &&
            p.getProperty("version", "").matches("[0-9A-Za-z.+-]{1,60}") && validTime(p.getProperty("builtAt"));
        // stdout is intentional: available from kubectl logs even if profile validation fails.
        System.out.println("MTC_BUILD_IDENTITY component=" + COMPONENT +
            (committed ? " status=COMMITTED version=" + p.getProperty("version") + " release=" + p.getProperty("release") +
            " revision=" + p.getProperty("revision") + " builtAt=" + p.getProperty("builtAt") : candidate ?
            " status=CANDIDATE version=" + p.getProperty("version") + " baseRevision=" + p.getProperty("baseRevision") +
            " sourceSha256=" + p.getProperty("sourceSha256") + " builtAt=" + p.getProperty("builtAt") : " status=UNVERIFIED"));
        String profile = MtcDeploymentPolicy.profile(env.getProperty("MTC_DEPLOYMENT_PROFILE"), env.getActiveProfiles(),
            System.getenv("KUBERNETES_SERVICE_HOST") != null, committed);
        for (List<String> keys : List.of(MtcDeploymentPolicy.REQUIRED, MtcDeploymentPolicy.OPTIONAL, MtcDeploymentPolicy.LAB_ONLY))
            for (String key : keys) System.out.println("MTC_FEATURE_STATUS component=" + COMPONENT + " key=" + key +
                " state=" + MtcDeploymentPolicy.flag(readFlag(env,key)));
        if (MtcDeploymentPolicy.institutional(profile)) {
            List<String> bad = MtcDeploymentPolicy.failures(key -> readFlag(env,key));
            if (!committed || !bad.isEmpty()) throw new IllegalStateException("MTC_CONFIGURATION_ACCEPTANCE FAIL " +
                (!committed ? "UNVERIFIED_ARTIFACT " : "") + String.join(",",bad));
            System.out.println("MTC_CONFIGURATION_ACCEPTANCE PASS profile=" + profile + " scope=STARTUP_FLAG_POLICY_ONLY");
        } else System.out.println("MTC_CONFIGURATION_ACCEPTANCE NOT_INSTITUTIONAL");
    }
}

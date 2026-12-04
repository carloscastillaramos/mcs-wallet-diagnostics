package pe.gob.mtc.wallet.diagnostics.deployment;

import java.util.*;
import java.util.function.Function;

/** Pure, allowlisted startup policy; never returns property values other than booleans. */
final class MtcDeploymentPolicy {
    static final List<String> REQUIRED = List.of("mcs.diagnostics.cognito.enabled");
    static final List<String> OPTIONAL = List.of();
    static final List<String> LAB_ONLY = List.of();
    static String flag(String raw) {
        if (raw == null) return "UNSET";
        if ("true".equalsIgnoreCase(raw)) return "ENABLED";
        if ("false".equalsIgnoreCase(raw)) return "DISABLED";
        return "INVALID";
    }
    static String profile(String declared, String[] active, boolean kubernetes, boolean committed) {
        String profile = declared == null ? "UNSPECIFIED" : declared.toUpperCase(Locale.ROOT);
        if (!Set.of("UNSPECIFIED", "LOCAL", "LAB", "QA", "PRD").contains(profile))
            throw new IllegalStateException("MTC_CONFIGURATION_ACCEPTANCE FAIL INVALID_DEPLOYMENT_PROFILE");
        for (String p : active) {
            String a = p.toUpperCase(Locale.ROOT);
            if ((a.equals("QA") || a.equals("PRD") || a.equals("PROD") || a.equals("PRODUCTION")) &&
                !profile.equals(a.equals("QA") ? "QA" : "PRD"))
                throw new IllegalStateException("MTC_CONFIGURATION_ACCEPTANCE FAIL PROFILE_MISMATCH");
            if ((a.equals("LAB") || a.startsWith("MTC-LAB") || a.equals("LOCAL")) && institutional(profile))
                throw new IllegalStateException("MTC_CONFIGURATION_ACCEPTANCE FAIL LAB_PROFILE_IN_AWS");
        }
        if ((kubernetes || committed) && !institutional(profile))
            throw new IllegalStateException("MTC_CONFIGURATION_ACCEPTANCE FAIL INSTITUTIONAL_PROFILE_REQUIRED");
        return profile;
    }
    static boolean institutional(String p) { return p.equals("QA") || p.equals("PRD"); }
    static List<String> failures(Function<String,String> read) {
        List<String> bad = new ArrayList<>();
        for (String k : REQUIRED) if (!flag(read.apply(k)).equals("ENABLED")) bad.add(k);
        for (String k : LAB_ONLY) if (!Set.of("UNSET","DISABLED").contains(flag(read.apply(k)))) bad.add(k);
        for (String k : OPTIONAL) if (flag(read.apply(k)).equals("INVALID")) bad.add(k);
        return bad;
    }
}

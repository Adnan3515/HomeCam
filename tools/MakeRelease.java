import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.Certificate;
import java.util.*;

/**
 * Makes the files for a GitHub release that the app's "App updates" accepts.
 * From the AFCam folder, after "gradlew assembleRelease":   java tools/MakeRelease.java
 * Writes release/AFCam.apk, release/update.json and release/update.json.sig. Attach all three to a release
 * named v<versionName>. The key is the one the app is signed with; it stays on this PC.
 * Another key: java -Dkeystore=path -Dalias=name -Dpass=password tools/MakeRelease.java
 */
public class MakeRelease {
    public static void main(String[] a) throws Exception {
        Path out = Paths.get("app/build/outputs/apk/release");
        String meta = Files.readString(out.resolve("output-metadata.json")), gradle = Files.readString(Paths.get("app/build.gradle.kts"));
        String code = find(meta, "\"versionCode\":\\s*(\\d+)"), name = find(meta, "\"versionName\":\\s*\"([^\"]+)\""), min = find(gradle, "minSdk = (\\d+)");
        byte[] apk = Files.readAllBytes(out.resolve("app-release.apk"));
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(apk));
        byte[] json = ("{\"package\":\"com.homecam.viewer\",\"versionCode\":" + code + ",\"versionName\":\"" + name + "\",\"minSdk\":" + min
            + ",\"apk\":\"AFCam.apk\",\"size\":" + apk.length + ",\"sha256\":\"" + sha + "\"}\n").getBytes("UTF-8");

        char[] pass = System.getProperty("pass", "android").toCharArray();
        String alias = System.getProperty("alias", "androiddebugkey");
        KeyStore ks = KeyStore.getInstance(new File(System.getProperty("keystore", System.getProperty("user.home") + "/.android/debug.keystore")), pass);
        PrivateKey key = (PrivateKey) ks.getKey(alias, pass);
        Certificate cert = ks.getCertificate(alias);
        String alg = key.getAlgorithm().equals("EC") ? "SHA256withECDSA" : "SHA256withRSA";
        Signature s = Signature.getInstance(alg); s.initSign(key); s.update(json); byte[] sig = s.sign();
        s.initVerify(cert); s.update(json); if (!s.verify(sig)) throw new Exception("signature check failed");

        Path rel = Files.createDirectories(Paths.get("release"));
        Files.write(rel.resolve("AFCam.apk"), apk); Files.write(rel.resolve("update.json"), json);
        Files.writeString(rel.resolve("update.json.sig"), Base64.getEncoder().encodeToString(sig) + "\n");
        System.out.println("release/ is ready: v" + name + " (" + code + "), " + apk.length / 1_000_000 + " MB");
        System.out.println("certificate SHA-256: " + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded())));
    }
    static String find(String t, String re) { var m = java.util.regex.Pattern.compile(re).matcher(t); if (!m.find()) throw new RuntimeException("not found: " + re); return m.group(1); }
}

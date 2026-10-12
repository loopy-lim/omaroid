"""Pinned public CA recovery with real file ownership and certificate parsing."""
from pathlib import Path
import gzip
import hashlib
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')
SDK = Path.home() / 'Library/Android/sdk/platforms/android-36/android.jar'

class RuntimeTrustTests(unittest.TestCase):
    def test_stock_missing_bundle_and_custom_trust_preservation(self):
        source = gzip.decompress((ROOT / 'tests/fixtures/mozilla-trust-source.p11-kit.gz').read_bytes())
        self.assertEqual(hashlib.sha256(source).hexdigest(), 'f1f3fabd78e17d7436093b5c69b91e4ac898d6b57ff3bb20f0de7ae22f3d4d55')
        bridge = '''package dev.loopy.desktop; class OmarchySessionBridge {
static byte[] bounded(java.io.InputStream input) throws java.io.IOException {return input.readAllBytes();}
static String hash(byte[] bytes) {try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new RuntimeException(e);}}
}'''
        case = r'''package dev.loopy.desktop;
import java.nio.file.*; import java.util.*;
public class TrustCase {
 static void check(boolean value){if(!value)throw new AssertionError("trust policy");}
 public static void main(String[] args)throws Exception{
 Path root=Path.of(args[0]),source=root.resolve(RuntimeTrust.SOURCE),target=root.resolve(RuntimeTrust.GUEST);
 Files.createDirectories(source.getParent());Files.copy(Path.of(args[1]),source);Files.createDirectories(target.getParent());
 for(String base:List.of("etc/ca-certificates/trust-source","usr/share/ca-certificates/trust-source"))
  for(String name:List.of("anchors","blocklist"))Files.createDirectories(root.resolve(base).resolve(name));
 check(RuntimeTrust.needsDefault(root));
 Files.writeString(target,"CUSTOM CERTIFICATE");check(!RuntimeTrust.needsDefault(root));check(Files.readString(target).equals("CUSTOM CERTIFICATE"));Files.delete(target);
 Files.createFile(target);check(!RuntimeTrust.needsDefault(root));Files.setPosixFilePermissions(target,Set.of());check(RuntimeTrust.needsDefault(root));Files.delete(target);
 Path custom=root.resolve("etc/ca-certificates/trust-source/anchors/custom.pem");Files.writeString(custom,"CUSTOM ANCHOR");check(!RuntimeTrust.needsDefault(root));Files.delete(custom);
 Files.createSymbolicLink(target,source);check(!RuntimeTrust.needsDefault(root));Files.delete(target);
 byte[] original=Files.readAllBytes(source);Files.writeString(source,"MODIFIED TRUST");check(!RuntimeTrust.needsDefault(root));Files.write(source,original);
 Path files=Files.createDirectory(root.resolve("app-files"));byte[] bundle=Files.readAllBytes(Path.of(args[2]));
 check(java.security.cert.CertificateFactory.getInstance("X.509").generateCertificates(new java.io.ByteArrayInputStream(bundle)).size()==121);
 Path published=RuntimeTrust.publish(files,bundle);check(Arrays.equals(bundle,Files.readAllBytes(published)));check(RuntimeTrust.publish(files,bundle).equals(published));
 Files.writeString(published,"KEEP CUSTOM");try{RuntimeTrust.publish(files,bundle);throw new AssertionError();}catch(java.io.IOException expected){}check(Files.readString(published).equals("KEEP CUSTOM"));
 Files.delete(published);Files.createSymbolicLink(published,source);try{RuntimeTrust.publish(files,bundle);throw new AssertionError();}catch(java.io.IOException expected){}check(Arrays.equals(original,Files.readAllBytes(source)));
 System.out.println("public CA recovery and custom trust preservation passed");
 }
}'''
        with tempfile.TemporaryDirectory() as tmp:
            base=Path(tmp); (base/'OmarchySessionBridge.java').write_text(bridge);(base/'TrustCase.java').write_text(case)
            (base/'source').write_bytes(source);(base/'root').mkdir()
            result=subprocess.run([str(JDK/'javac'),'-cp',str(SDK),'-d',tmp,str(base/'OmarchySessionBridge.java'),str(base/'TrustCase.java'),str(ROOT/'android/src/dev/loopy/desktop/RuntimeTrust.java')],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stderr)
            result=subprocess.run([str(JDK/'java'),'-cp',tmp+':'+str(SDK),'dev.loopy.desktop.TrustCase',str(base/'root'),str(base/'source'),str(ROOT/'android/assets/omarchy-native/mozilla-ca-anchors.pem')],capture_output=True,text=True)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)

package pe.gob.mtc.wallet.diagnostics.deployment;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
class Rc148DeploymentPolicyTest {
 @Test void allRequiredAndLabOff() { Map<String,String> m=new HashMap<>(); MtcDeploymentPolicy.REQUIRED.forEach(k->m.put(k,"true")); assertTrue(MtcDeploymentPolicy.failures(m::get).isEmpty()); }
 @Test void eachMissingControlDenied() { for(String key:MtcDeploymentPolicy.REQUIRED){Map<String,String> m=new HashMap<>(); MtcDeploymentPolicy.REQUIRED.forEach(k->m.put(k,"true")); m.remove(key);assertEquals(List.of(key),MtcDeploymentPolicy.failures(m::get));} }
 @Test void labAndInvalidDenied() { for(String key:MtcDeploymentPolicy.LAB_ONLY){Map<String,String> m=new HashMap<>(); MtcDeploymentPolicy.REQUIRED.forEach(k->m.put(k,"true")); m.put(key,"true");assertEquals(List.of(key),MtcDeploymentPolicy.failures(m::get));} assertEquals("INVALID",MtcDeploymentPolicy.flag("secret-value")); }
 @Test void profiles() { assertEquals("QA",MtcDeploymentPolicy.profile("QA",new String[]{"qa"},true,true)); assertThrows(IllegalStateException.class,()->MtcDeploymentPolicy.profile("LAB",new String[0],true,false)); assertThrows(IllegalStateException.class,()->MtcDeploymentPolicy.profile("QA",new String[]{"local"},false,true)); assertThrows(IllegalStateException.class,()->MtcDeploymentPolicy.profile(null,new String[]{"prod"},false,false)); assertEquals("UNSPECIFIED",MtcDeploymentPolicy.profile(null,new String[0],false,false)); }
 @Test void metadataCannotBeEnvironmentOnly() { Properties p=new Properties(); assertFalse(MtcDeploymentInitializer.committed(p)); p.setProperty("component","mcs-wallet-diagnostics");p.setProperty("status","COMMITTED");p.setProperty("revision","a".repeat(40));p.setProperty("release","RC148");p.setProperty("version","1.0.0");p.setProperty("builtAt","2026-12-03T00:00:00Z");assertTrue(MtcDeploymentInitializer.committed(p));p.setProperty("revision","short");assertFalse(MtcDeploymentInitializer.committed(p)); }
}

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class ResolverTests {
 static int n;
 static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);System.out.println("PASS: "+name);n++;}
 interface Attempt {void run()throws Exception;}
 static void rejects(Attempt a,String msg,String name)throws Exception{boolean ok=false;try{a.run();}catch(PackResolver.Reject e){ok=e.getMessage().contains(msg);if(!ok)throw e;}check(ok,name);}
 static PackResolver.Mod mod(String id,String v,int sides,boolean top,Map<String,Object> depends,Map<String,Object> breaks){return new PackResolver.Mod(id,v,sides,top,id,List.of(),depends,breaks,Map.of());}
 static PackResolver.Mod shared(String id,String v,Map<String,Object> deps){return mod(id,v,3,true,deps,Map.of());}
 static PackResolver.FileInfo file(String name){return new PackResolver.FileInfo(name+".jar",PackResolver.CDN+"data/x/versions/y/"+name+".jar","a".repeat(40),"b".repeat(128),10);}
 static PackResolver.Candidate candidate(String project,String id,String version,String channel,PackResolver.Edge... deps){return new PackResolver.Candidate(project,id,version,channel,"2026-01-01",List.of(deps),file(id));}
 static PackResolver.Edge dep(String p,String pin){return new PackResolver.Edge(p,pin,false);}
 static PackResolver.Edge conflict(String p,String pin){return new PackResolver.Edge(p,pin,true);}
 static PackResolver.Need root(String p,int sides){return new PackResolver.Need(p,"",sides,true);}
 static final class Fixture implements PackResolver.Catalog {
  Map<String,PackResolver.Project> projects=new HashMap<>();Map<String,PackResolver.Candidate> versions=new HashMap<>();Map<String,List<PackResolver.Candidate>> lists=new HashMap<>();Map<String,List<PackResolver.Mod>> metadata=new HashMap<>();
  Fixture add(String p,int sides,PackResolver.Candidate c,PackResolver.Mod... m){projects.put(p,new PackResolver.Project(p,p,p,sides));versions.put(c.id(),c);lists.computeIfAbsent(p,k->new ArrayList<>()).add(c);metadata.put(c.id(),List.of(m));return this;}
  public PackResolver.Project project(String p){return Objects.requireNonNull(projects.get(p),p);} public PackResolver.Candidate version(String id){return Objects.requireNonNull(versions.get(id),id);} public List<PackResolver.Candidate> versions(String p){return lists.getOrDefault(p,List.of());} public List<PackResolver.Mod> mods(PackResolver.Candidate c){return metadata.get(c.id());}
  PackResolver.Selection solve(PackResolver.Need... r)throws Exception{return new PackResolver.Solver(this,List.of(r)).solve();}
 }
 static byte[] jar(Map<String,Object> json,Map<String,byte[]> files)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();try(ZipOutputStream z=new ZipOutputStream(b)){z.putNextEntry(new ZipEntry("fabric.mod.json"));z.write(PackResolver.Json.write(json).getBytes(StandardCharsets.UTF_8));z.closeEntry();for(var e:files.entrySet()){z.putNextEntry(new ZipEntry(e.getKey()));z.write(e.getValue());z.closeEntry();}}return b.toByteArray();}
 static Map<String,Object> metadata(String id,String version,String env,Object... extra){var x=PackResolver.map("schemaVersion",1,"id",id,"version",version,"environment",env);x.putAll(PackResolver.map(extra));return x;}
 static void mainTests(Path tmp)throws Exception{
  check(PackResolver.matches("0.19.2",">=0.18.4 <0.20.0"),"compound version range");
  check(!PackResolver.matches("0.18.4",">=0.18.5"),"reject too-old loader");
  check(PackResolver.matches("1.21.11","1.21.x"),"wildcard version");
  check(PackResolver.matches("1.21.11","1.x.x"),"repeated Fabric wildcards");
  check(PackResolver.matches("1.21.11-alpha.1",">=1.21.11-"),"Fabric empty prerelease range boundary");
  check(PackResolver.compare("1.21.11-","1.21.11-1")<0,"empty prerelease before numeric prerelease");
  check(PackResolver.environment(List.of("client","server"))==3,"documented environment array");
  check(PackResolver.matches("1.21.11",List.of("1.21.10","1.21.11")),"OR predicate list");
  check(!PackResolver.matches("1.21.11-alpha.1",">=1.21.11"),"prerelease not newer than release");
  check(PackResolver.matches("21.11.153+fabric","21.11.153"),"semantic build metadata ignored");
  check(!PackResolver.matches("2.0.0","^1.0.0"),"caret major boundary");
  check(!PackResolver.matches("1.3.0","~1.2.0"),"tilde minor boundary");
  rejects(()->PackResolver.matches("1.0",""),"Empty version predicate","reject empty predicate");
  check(PackResolver.matches("custom-build","custom-build"),"opaque exact version");
  rejects(()->PackResolver.matches("custom-build",">=1.0"),"Non-semantic range","unknown range fails closed");
  check(PackResolver.compare("1.0.0-beta.10","1.0.0-beta.2")>0,"numeric prerelease comparison");
  check(PackResolver.Json.write(PackResolver.json("{\"x\":[true,null,\"русский\\n\",1]}".getBytes(StandardCharsets.UTF_8))).contains("русский"),"JSON roundtrip Unicode");
  var loader=shared("mainmod","1.0",Map.of("fabricloader",">=0.19.2"));
  rejects(()->PackResolver.validate(List.of(loader),2,"0.18.4"),"requires fabricloader","JAR rejects inadequate loader");
  PackResolver.validate(List.of(loader),2,"0.19.2");check(true,"JAR accepts matching loader");
  var f1=new Fixture().add("a",3,candidate("a","a1","1.0","release"),loader);
  check(f1.solve(root("a",3)).loader().equals("0.19.2"),"automatically select first compatible verified loader");
  var f2=new Fixture().add("a",3,candidate("a","a2","2.0","release",dep("lib","l2")),shared("aa","2",Map.of())).add("a",3,candidate("a","a1","1.0","release",dep("lib","l1")),shared("aa","1",Map.of())).add("b",3,candidate("b","b1","1.0","release",dep("lib","l1")),shared("bb","1",Map.of())).add("lib",3,candidate("lib","l2","2.0","release"),shared("lib","2",Map.of())).add("lib",3,candidate("lib","l1","1.0","release"),shared("lib","1",Map.of()));
  var sel=f2.solve(root("a",3),root("b",3));check(sel.chosen().get("a").id().equals("a1")&&sel.chosen().get("lib").id().equals("l1"),"backtrack conflicting exact pins");
  var f3=new Fixture().add("a",3,candidate("a","a2","2.0","release",conflict("b","")),shared("aa","2",Map.of())).add("a",3,candidate("a","a1","1.0","release"),shared("aa","1",Map.of())).add("b",3,candidate("b","b1","1.0","release"),shared("bb","1",Map.of()));
  check(f3.solve(root("a",3),root("b",3)).chosen().get("a").id().equals("a1"),"backtrack Modrinth incompatible edge");
  var f4=new Fixture().add("a",3,candidate("a","a1","1.0","release",dep("lib","")),shared("aa","1",Map.of("lib",">=2"))).add("lib",3,candidate("lib","l1","1.0","release"),shared("lib","1",Map.of())).add("lib",3,candidate("lib","l2","2.0","beta"),shared("lib","2",Map.of()));
  check(f4.solve(root("a",3)).chosen().get("lib").id().equals("l2"),"backtrack to beta dependency on internal version mismatch");
  var f5=new Fixture().add("a",3,candidate("a","a1","1.0","release",dep("lib","")),shared("aa","1",Map.of())).add("lib",1,candidate("lib","l1","1.0","release"),mod("lib","1",1,true,Map.of(),Map.of()));
  rejects(()->f5.solve(root("a",3)),"Required side unavailable","reject side mismatch instead of trimming server");
  check(f5.solve(root("a",1)).needs().get("lib").sides()==1,"client-only dependency retained on client");
  var f6=new Fixture().add("a",3,candidate("a","a1","1.0","release",dep("lib","")),shared("aa","1",Map.of())).add("lib",3,candidate("lib","l1","1.0","release"),mod("lib","1",1,true,Map.of(),Map.of()));
  rejects(()->f6.solve(root("a",3)),"Required side unavailable in JAR","actual JAR environment overrides incorrect API side");
  var f7=new Fixture().add("a",3,candidate("a","a1","1.0","release",dep("lib","")),shared("aa","1",Map.of())).add("b",3,candidate("b","b1","1.0","release",dep("lib","")),shared("bb","1",Map.of())).add("lib",3,candidate("lib","l1","1.0","release",dep("deep","")),shared("lib","1",Map.of())).add("deep",3,candidate("deep","d1","1.0","release"),shared("deep","1",Map.of()));
  check(f7.solve(root("a",1),root("b",2)).needs().get("deep").sides()==3,"propagate late side expansion transitively");
  var f8=new Fixture().add("a",3,candidate("a","a1","1.0","beta"),shared("aa","1",Map.of()));
  rejects(()->f8.solve(root("a",3)),"No compatible release/beta","root beta not auto-selected");
  var f9=new Fixture().add("a",3,candidate("a","a1","1.0","release"),shared("aa","1",Map.of("unknownlib","*")));
  rejects(()->f9.solve(root("a",3)),"requires unknownlib","internal missing dependency is never ignored");
  rejects(()->PackResolver.validate(List.of(shared("alpha","1",Map.of()),shared("alpha","2",Map.of())),2,"0.18.4"),"Duplicate top-level","duplicate top-level ID rejected");
  rejects(()->PackResolver.validate(List.of(mod("alpha","1",3,true,Map.of(),Map.of("beta","*")),shared("beta","1",Map.of())),2,"0.18.4"),"breaks beta","hard breaks metadata rejected");
  // 18 independent duplicate nested groups would exceed the old 20k budget
  // before discovering a missing mandatory provider. It must fail immediately.
  List<PackResolver.Mod> many=new ArrayList<>();many.add(shared("missing_top","1",Map.of("missing_lib","*")));
  for(int j=0;j<18;j++){many.add(mod("nested_"+j,"1",3,false,Map.of(),Map.of()));many.add(mod("nested_"+j,"2",3,false,Map.of(),Map.of()));}
  rejects(()->PackResolver.validate(many,2,"0.18.4"),"requires missing_lib","early missing provider diagnostic avoids nested search explosion");
  List<PackResolver.Mod> singleton=new ArrayList<>();singleton.add(shared("singleton_top","1",Map.of("singleton_0","*")));
  for(int j=0;j<250;j++)singleton.add(mod("singleton_"+j,"1",3,false,Map.of(),Map.of()));
  PackResolver.validate(singleton,2,"0.18.4");check(true,"singleton nested libraries validated without recursive branches");
  var early=new Fixture().add("a",3,candidate("a","a1","1","release"),shared("a","1",Map.of("b",">=2"))).add("b",3,candidate("b","b1","1","release"),shared("b","1",Map.of()));
  rejects(()->early.solve(root("a",3),root("b",3)),"requires b","early top-level version contradiction is rejected");
  var provider=new PackResolver.Mod("lib","2",3,true,"lib",List.of("alias"),Map.of(),Map.of(),Map.of());
  PackResolver.validate(List.of(provider,shared("alpha","1",Map.of("alias",">=2"))),2,"0.18.4");check(true,"provided mod aliases satisfy dependency");
  byte[] nested=jar(metadata("nested_lib","2.1","*"),Map.of());
  byte[] parent=jar(metadata("parent_mod","1.0","*","depends",Map.of("nested_lib",">=2"),"jars",List.of(Map.of("file","META-INF/jars/nested.jar"))),Map.of("META-INF/jars/nested.jar",nested));
  Path parentPath=tmp.resolve("parent.jar");Files.write(parentPath,parent);var mods=PackResolver.readMods(parentPath,"parent");check(mods.size()==2,"read nested fabric.mod.json from real ZIP JAR");PackResolver.validate(mods,1,"0.18.4");PackResolver.validate(mods,2,"0.18.4");check(true,"nested library satisfies both side dependency");
  Path wrong=tmp.resolve("wrong.jar");Files.write(wrong,jar(metadata("wrong_mod","1","*","jars",List.of(Map.of("file","missing.jar"))),Map.of()));rejects(()->PackResolver.readMods(wrong,"wrong"),"Missing nested JAR","detect missing declared embedded JAR");
  Path badNested=tmp.resolve("badnested.jar");Files.write(badNested,jar(metadata("bad_parent","1","*","jars",List.of(Map.of("file","nested.jar"))),Map.of("nested.jar",jar(metadata("bad_child","1","*","depends",Map.of("missing_lib","*")),Map.of()))));rejects(()->PackResolver.validate(PackResolver.readMods(badNested,"bad"),2,"0.18.4"),"requires missing_lib","inspect dependencies inside nested JAR");
  var f10=new Fixture().add("a",3,candidate("a","a1","1","release"),shared("aa","1",Map.of("lib",">=2")),mod("lib","1",3,false,Map.of(),Map.of()),mod("lib","2",3,false,Map.of(),Map.of()));check(f10.solve(root("a",3)).chosen().size()==1,"choose compatible nested library version");
  // Legacy PowerShell cache regression, malformed API payload, mirror and offline fallback.
  String versionUrl=PackResolver.API+"/project/P7dR8mSH/version?loaders=x";
  var valid=PackResolver.map("id","v1","project_id","P7dR8mSH","files",List.of(),"loaders",List.of("fabric"),"game_versions",List.of("1.21.11"));
  var metadataRoot=tmp.resolve("metadata-test");var cacheFile=metadataRoot.resolve("metadata").resolve(PackResolver.hash(versionUrl.getBytes(StandardCharsets.UTF_8),"SHA-256")+".json");
  PackResolver.atomic(cacheFile,PackResolver.Json.write(valid).getBytes(StandardCharsets.UTF_8));
  var off=new PackResolver.Network(metadataRoot){@Override byte[] request(String url,long limit)throws IOException{throw new AssertionError("Unexpected network request: "+url);}};
  check(PackResolver.arr(off.get(versionUrl)).size()==1,"legacy singleton version cache repaired offline");
  check(PackResolver.json(Files.readAllBytes(cacheFile)) instanceof List<?>,"legacy repair persisted as JSON list");
  PackResolver.atomic(cacheFile,"{\"error\":\"bad cache\"}".getBytes(StandardCharsets.UTF_8));
  int[] calls={0};var refresh=new PackResolver.Network(metadataRoot){@Override byte[] request(String url,long limit){calls[0]++;return PackResolver.Json.write(calls[0]==1?PackResolver.map("error","bad upstream"):List.of(valid)).getBytes(StandardCharsets.UTF_8);}};
  check(PackResolver.arr(refresh.get(versionUrl)).size()==1&&calls[0]==2,"invalid cached and primary response replaced by valid mirror list");
  check(PackResolver.json(Files.readAllBytes(cacheFile)) instanceof List<?>,"only validated response persisted");
  Files.setLastModifiedTime(cacheFile,java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()-172800000L));
  var stale=new PackResolver.Network(metadataRoot){@Override byte[] request(String url,long limit)throws IOException{throw new IOException("offline fixture");}};
  check(PackResolver.arr(stale.get(versionUrl)).size()==1,"validated stale cache works offline");
  PackResolver.atomic(cacheFile,"{\"error\":\"bad cache\"}".getBytes(StandardCharsets.UTF_8));
  boolean refused=false;try{new PackResolver.Network(metadataRoot){@Override byte[] request(String url,long limit)throws IOException{throw new IOException("offline fixture");}}.get(versionUrl);}catch(IOException e){refused=e.getMessage().contains("valid metadata");}check(refused,"invalid stale cache never silently used");
  boolean wrongProject=false;try{PackResolver.Network.metadata(versionUrl,List.of(PackResolver.map("id","v1","project_id","wrong","files",List.of(),"loaders",List.of(),"game_versions",List.of())),true);}catch(IllegalArgumentException ex){wrongProject=true;}check(wrongProject,"wrong-project metadata rejected");
  // Build and revalidate a genuine mrpack using only verified cached JARs, no network.
  Path cache=tmp.resolve("cache");Files.createDirectories(cache.resolve("mods"));String sha1=PackResolver.hash(parent,"SHA-1"),sha512=PackResolver.hash(parent,"SHA-512");Files.write(cache.resolve("mods").resolve(sha512+".jar"),parent);
  var fi=new PackResolver.FileInfo("parent.jar",PackResolver.CDN+"data/x/versions/y/parent.jar",sha1,sha512,parent.length);var can=new PackResolver.Candidate("parent","p1","1","release","2026",List.of(),fi);var out=tmp.resolve("fixture.mrpack");PackResolver.writePack(out,"Fixture",new PackResolver.Selection(Map.of("parent",can),Map.of("parent",new PackResolver.Requirement("",3,true)),"0.18.4"));PackResolver.validatePack(out,new PackResolver.Network(cache));check(true,"generated mrpack validates both sides offline from hashed cache");
  var fiBad=new PackResolver.FileInfo("parent.jar",fi.url(),sha1,sha512,parent.length+1);check(!new PackResolver.Network(cache).matches(cache.resolve("mods").resolve(sha512+".jar"),fiBad),"reject cache file with wrong size");
  byte[] corrupt=parent.clone();corrupt[corrupt.length-1]^=1;Files.write(cache.resolve("mods").resolve(sha512+".jar"),corrupt);check(!new PackResolver.Network(cache).matches(cache.resolve("mods").resolve(sha512+".jar"),fi),"reject cache file with wrong hash");
  String gh="https://raw.githubusercontent.com/example/pack/"+"a".repeat(40)+"/community/1.21.11/";
  var mirrorNet=new PackResolver.Network(tmp.resolve("github-cache"),gh){final List<String> requests=new ArrayList<>();@Override byte[] request(String url,long limit)throws IOException{requests.add(url);if(!url.startsWith(gh))throw new IOException("upstream blocked");if(url.endsWith(".json"))return PackResolver.Json.write(List.of(valid)).getBytes(StandardCharsets.UTF_8);if(url.endsWith(".jar"))return parent;if(url.endsWith("profile.sha256"))try{return PackResolver.hash(out,"SHA-256").getBytes(StandardCharsets.UTF_8);}catch(Exception e){throw new IOException(e);}if(url.endsWith(".mrpack"))return Files.readAllBytes(out);throw new IOException("not found");}};
  check(PackResolver.arr(mirrorNet.get(versionUrl)).size()==1,"GitHub metadata fallback when both normal sources fail");
  check(mirrorNet.requests.size()==3&&mirrorNet.requests.get(0).startsWith(PackResolver.API)&&mirrorNet.requests.get(1).contains("mcimirror")&&mirrorNet.requests.get(2).startsWith(gh),"GitHub only after both normal sources");
  check(mirrorNet.matches(mirrorNet.jar(fi),fi),"GitHub JAR fallback verifies exact size and both hashes");
  check(mirrorNet.requests.get(mirrorNet.requests.size()-1).equals(gh+"mods/"+sha512+".jar"),"GitHub JAR content-addressed URL");
  Path fallback=tmp.resolve("fallback/full.mrpack");PackResolver.fallbackPack(fallback,mirrorNet);check(Arrays.equals(Files.readAllBytes(fallback),Files.readAllBytes(out)),"exact GitHub pack validated and published");
  var badGithub=new PackResolver.Network(tmp.resolve("bad-github"),gh){@Override byte[] request(String url,long limit)throws IOException{if(url.startsWith(gh))return corrupt;throw new IOException("offline");}};
  boolean badHash=false;try{badGithub.jar(fi);}catch(IOException e){badHash=true;}check(badHash&&!Files.exists(badGithub.cache.resolve("mods").resolve(sha512+".jar")),"wrong GitHub JAR rejected and never cached");
  var wrongPack=new PackResolver.Network(tmp.resolve("bad-profile"),gh){@Override byte[] request(String url,long limit)throws IOException{return url.endsWith("profile.sha256")?"0".repeat(64).getBytes(StandardCharsets.UTF_8):Files.readAllBytes(out);}};
  byte[] preserved=Files.readAllBytes(fallback);rejects(()->PackResolver.fallbackPack(fallback,wrongPack),"hash mismatch","reject wrong GitHub profile checksum");check(Arrays.equals(preserved,Files.readAllBytes(fallback)),"failed GitHub profile preserves previous file");
  check(mirrorNet.allowed(java.net.URI.create(gh+"mods/"+sha512+".jar"))&&!mirrorNet.allowed(java.net.URI.create(gh+"%2e%2e/secret"))&&!mirrorNet.allowed(java.net.URI.create(gh+"mods/other.jar")),"mirror permits only pinned expected file paths");
  boolean badBranch=false;try{new PackResolver.Network(cache,gh.replace("a".repeat(40),"main"));}catch(IllegalArgumentException ex){badBranch=true;}check(badBranch,"mutable GitHub branch rejected");
  boolean unsafe=false;try{new PackResolver.FileInfo("../a.jar",fi.url(),sha1,sha512,parent.length);}catch(IllegalArgumentException ex){unsafe=true;}check(unsafe,"reject path traversal in filename");
  unsafe=false;try{new PackResolver.FileInfo("CON.jar",fi.url(),sha1,sha512,parent.length);}catch(IllegalArgumentException ex){unsafe=true;}check(unsafe,"reject Windows device filename");
  unsafe=false;try{new PackResolver.FileInfo("safe.jar","https://unknown.example/a.jar",sha1,sha512,parent.length);}catch(IllegalArgumentException ex){unsafe=true;}check(unsafe,"reject untrusted download source");
  check(PackResolver.roots(false).size()==20&&PackResolver.roots(true).size()==13,"18 multiplayer mods plus 2 explicit shared libraries and 13 client roots");
 }
 public static void main(String[] args)throws Exception{Path tmp=Files.createTempDirectory("h1r0-tests-");try{mainTests(tmp);System.out.println("PASS: "+n+" executable Java regression tests");}finally{try(var files=Files.walk(tmp)){for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}}
}

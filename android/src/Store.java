package br.com.tchello.pace;
import android.content.*;import android.database.*;import android.database.sqlite.*;import android.security.keystore.*;import org.json.*;import java.io.*;import java.net.*;import java.security.*;import java.security.cert.CertificateFactory;import java.util.*;import javax.net.ssl.*;import ai.onnxruntime.*;
class Store {
 final SQLiteDatabase db;final SharedPreferences pref;final Context app;static final String alias="pace1";
 private static final String reader="pace-read-v2";
 private static final Object channelLock=new Object();
 private volatile long validThrough;
 private String published=SyncImage.START;
 private SSLSocketFactory sockets;
 private String pinned;
 volatile long epoch, attempts, observed, estimatedAt;
 volatile double estimatedLeft=Double.NaN;
 volatile String estimateStatus="";
 volatile String planProvider="codex", costModel="";
 boolean claudeCosts(){return "anthropic".equals(planProvider)&&"claude-v1".equals(costModel);}
 String planName(){return "anthropic".equals(planProvider)?"Claude · Anthropic":"none".equals(planProvider)?"Só atividade":"ChatGPT · Codex";}
 Store(Context ctx){
  app=ctx.getApplicationContext();pref=app.getSharedPreferences("link",0);
  db=app.openOrCreateDatabase("pace",0,null);
  Journal.setup(db,pref);
  pruneV2();
 }
 synchronized void pruneV2(){
  db.beginTransaction();
  try{
   SyncImage.prune(db,System.currentTimeMillis()/1000);
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
  publishSummary();
 }
 boolean pruneDue(){return System.currentTimeMillis()/1000>validThrough;}
 private synchronized void expireIfDue(){if(pruneDue())pruneV2();}
 static String enc(byte[] b){return Base64.getEncoder().encodeToString(b);}
 private volatile Map<String,String[]> names=Collections.emptyMap();
 private String label(String a,String id,int i){
  String[] row=names.get(a+":"+id);
  return row==null?"":row[i];
 }
 String title(String agent,String id){return label(agent,id,0);}
 String channel(String agent,String id){return label(agent,id,1);}
 String routine(String agent,String id){return label(agent,id,2);}
 int delegates(String agent,String id){String n=label(agent,id,3);return n.isEmpty()?0:Integer.parseInt(n);}
 private void publishSummary(){
  // A second Activity can own a separate connection to the same database.
  db.beginTransaction();
  try{
   readSummary();
   validThrough=SyncImage.nextPrune(db);
   published=SyncImage.request(db);
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
 }
 private void readSummary(){
  Map<String,String[]> fresh=new HashMap<>();
  try(Cursor c=db.rawQuery("SELECT a,id,title,channel,routine,delegates FROM labels",null)){
   while(c.moveToNext()){
    String title=c.getString(2),routine=c.getString(4);
    fresh.put(c.getString(0)+":"+c.getString(1),new String[]{title.isEmpty()?routine:title,c.getString(3),routine,c.getString(5)});
   }
  }
  names=fresh;
  try(Cursor c=db.rawQuery("SELECT provider FROM subscription_plan WHERE single=1",null)){
   planProvider=c.moveToFirst()?c.getString(0):"codex";
  }
  try(Cursor c=db.rawQuery("SELECT model FROM cost_source WHERE single=1",null)){
   costModel=c.moveToFirst()?c.getString(0):"";
  }
  // Local nicknames also belong to the window, including on offline upgrade.
  Set<String> aliases=new HashSet<>();
  for(String k:pref.getAll().keySet())if(k.startsWith("local_name:"))aliases.add(k);
  if(!aliases.isEmpty()){
   try(Cursor c=db.rawQuery("SELECT a,id FROM ledger UNION SELECT a,id FROM archive",null)){
    while(c.moveToNext())aliases.remove("local_name:"+c.getString(0)+":"+c.getString(1));
   }
   for(String k:aliases)if(!pref.edit().remove(k).commit())throw new IllegalStateException("Apelido indisponível");
  }
  try(Cursor c=db.rawQuery("SELECT epoch,attempts,observed,coalesce(estimate,-1),estimated_at,status FROM pace2 WHERE single=1",null)){
   if(c.moveToFirst()){
    epoch=c.getLong(0);attempts=c.getLong(1);observed=c.getLong(2);
    estimatedLeft=c.getDouble(3)<0?Double.NaN:c.getDouble(3);
    estimatedAt=c.getLong(4);estimateStatus=c.getString(5);
   }
  }
  try(Cursor c=db.rawQuery("SELECT summary,at FROM receipt JOIN last_good USING(single) WHERE single=1",null)){
   if(c.moveToFirst())pref.edit().putString("coverage_summary",c.getString(0)).putLong("last_good",c.getLong(1)).apply();
   else pref.edit().remove("coverage_summary").remove("last_good").remove("last_sync").remove("partial").apply();
  }
 }
 static final class Incomplete extends IOException {
  final boolean pending;
  Incomplete(boolean pending){super("Coleta incompleta");this.pending=pending;}
 }
 static final class NeedsUnlock extends IOException {
  NeedsUnlock(){super("Desbloqueie o celular");}
 }
 private static final class Denied extends SecurityException {}
 static final class UnconfirmedReader extends SecurityException {}
 private static void checkCollection(JSONObject data)throws Exception{
  if(data.optBoolean("pending")||data.optBoolean("loading"))throw new Incomplete(true);
  if(data.has("failed")){
   Object failed=data.get("failed");
   if(!Integer.valueOf(0).equals(failed)&&!Long.valueOf(0).equals(failed))throw new Incomplete(false);
  }
 }
 private JSONObject page(String cursor)throws Exception{
  JSONObject data=post("sync",cursor,null);
  checkCollection(data);
  return data;
 }
 JSONObject call(String op,String job,JSONObject pair)throws Exception{
  // Even two Activities cannot generate the aliases twice, race a cursor,
  // or commit an older same-second snapshot after a newer one.
  synchronized(channelLock){
   if((pair!=null)!=op.equals("pair"))throw new SecurityException();
   if(!op.equals("restart"))expireIfDue();
   if(!op.equals("sync"))return post(op,job,pair);
   return sync();
  }
 }
 private synchronized String request(){
  String cursor=SyncImage.request(db);
  // Another Activity may have published a new image since our last load.
  if(cursor.startsWith(SyncImage.START) && !published.equals(cursor))return SyncImage.START;
  return cursor;
 }
 private JSONObject sync()throws Exception{
  String cursor=request();
  JSONObject data=page(cursor);
  if(data.optBoolean("expired")){
   if(!cursor.startsWith("ledger-")||!Boolean.TRUE.equals(data.get("expired")))throw new IOException();
   SyncImage.expired(db,cursor);
   cursor=request();
   data=page(cursor);
  }
  if(data.has("unchanged")){
   expireIfDue();
   db.beginTransaction();
   try{
    SyncImage.confirm(db,cursor,data);
    db.setTransactionSuccessful();
   }finally{db.endTransaction();}
   return data;
  }
  try{merge(data);}catch(Exception invalid){
   // Only retire this cursor; a transport interruption keeps the checkpoint.
   SyncImage.expired(db,cursor);
   throw invalid;
  }
  return data;
 }
 private static void generate(String name)throws Exception{
  KeyPairGenerator gen=KeyPairGenerator.getInstance("EC","AndroidKeyStore");
  KeyGenParameterSpec.Builder spec=new KeyGenParameterSpec.Builder(name,KeyProperties.PURPOSE_SIGN)
   .setAlgorithmParameterSpec(new java.security.spec.ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256);
  if(alias.equals(name))spec.setUserAuthenticationRequired(true).setUserAuthenticationParameters(300,
   KeyProperties.AUTH_BIOMETRIC_STRONG|KeyProperties.AUTH_DEVICE_CREDENTIAL);
  else spec.setUnlockedDeviceRequired(true);
  gen.initialize(spec.build());gen.generateKeyPair();
 }
 private static String publicKey(KeyStore keys,String name)throws Exception{
  java.security.cert.Certificate cert=keys.getCertificate(name);
  if(cert==null)throw new SecurityException("Chave indisponível");
  return enc(cert.getPublicKey().getEncoded());
 }
 private static String sign(KeyStore keys,String name,String text)throws Exception{
  try{
   Signature sig=Signature.getInstance("SHA256withECDSA");
   PrivateKey key=(PrivateKey)keys.getKey(name,null);
   if(key==null)throw new SecurityException("Chave ausente");
   sig.initSign(key);sig.update(text.getBytes("UTF-8"));return enc(sig.sign());
  }catch(GeneralSecurityException|ProviderException e){
   for(Throwable t=e;t!=null;t=t.getCause()){
    if(t instanceof KeyPermanentlyInvalidatedException)throw new SecurityException("Chave invalidada",e);
    if(t instanceof UserNotAuthenticatedException)throw new NeedsUnlock();
   }
   throw new SecurityException("Chave indisponível",e);
  }
 }
 private void provision(KeyStore keys,String pub)throws Exception{
  String nonce=UUID.randomUUID().toString().replace("-","");
  JSONObject ack;
  try{ack=send(keys,alias,"authorize-read",nonce+":"+pub,null);}
  catch(Denied rejected){throw new UnconfirmedReader();}
  if(!Boolean.TRUE.equals(ack.get("authorized"))||!nonce.equals(ack.get("nonce")))throw new SecurityException();
  if(!pref.edit().putString("reader",pub).commit())throw new IOException();
 }
 private JSONObject post(String op,String job,JSONObject pair)throws Exception{
  KeyStore keys=KeyStore.getInstance("AndroidKeyStore");keys.load(null);
  if(pair!=null){
   if(epoch!=0||!pref.getString("url","").isEmpty()||!pref.getString("cert","").isEmpty()||
      !pref.getString("reader","").isEmpty()||!pref.getString("job","").isEmpty()||keys.containsAlias(reader))throw new SecurityException();
   if(!keys.containsAlias(alias))generate(alias);
   return send(keys,alias,op,job,pair);
  }
  if(op.equals("restart"))return send(keys,alias,op,job,null);
  if(!op.equals("sync")&&!op.equals("status"))throw new SecurityException();
  String bound=pref.getString("reader","");
  boolean fresh=!keys.containsAlias(reader);
  if(fresh){
   if(!bound.isEmpty()||!keys.containsAlias(alias))throw new SecurityException("Chave ausente");
   generate(reader);
  }
  String pub=publicKey(keys,reader);
  if(!bound.isEmpty()&&!bound.equals(pub))throw new SecurityException();
  JSONObject result;
  if(fresh){
   provision(keys,pub);
   result=send(keys,reader,op,job,null);
  }else{
   // If the ACK was lost, prove possession before asking for a new owner
   // signature. This works even after the 300-second window has closed.
   try{result=send(keys,reader,op,job,null);}
   catch(Denied denied){
    if(!bound.isEmpty())throw denied;
    provision(keys,pub);
    result=send(keys,reader,op,job,null);
   }
   if(bound.isEmpty())pref.edit().putString("reader",pub).apply();
  }
  if(op.equals("sync")&&SyncImage.START.equals(job)&&result.optBoolean("start_required"))
   return send(keys,alias,op,job,null);
  // Reconcile only the persisted UUID. Never retry the dispatch.
  if(op.equals("status")&&!job.isEmpty()&&job.equals(pref.getString("job",""))&&"unknown".equals(result.get("job")))
   return send(keys,alias,"status",job,null);
  return result;
 }
 private JSONObject send(KeyStore keys,String name,String op,String job,JSONObject pair)throws Exception{
  String url=pair!=null?pair.getString("url"):pref.getString("url","");String pem=pair!=null?pair.getString("cert"):pref.getString("cert","");URL u=new URL(url);if(!url.equals("https://127.0.0.1:38443/pace")&&!url.matches("https://100\\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\.[0-9]{1,3}\\.[0-9]{1,3}:38443/pace"))throw new IOException();
  if(reader.equals(name)&&!op.equals("sync")&&!op.equals("status"))throw new SecurityException();
  long stamp=System.currentTimeMillis()/1000;
  JSONObject j=new JSONObject().put("op",op).put("job",job).put("stamp",stamp).put("cursor",0L).put("key",publicKey(keys,name));
  if(pair!=null)j.put("token",pair.getString("token"));
  else j.put("sig",sign(keys,name,op+":"+stamp+":"+job+":0"));
  if(!pem.equals(pinned)){
   KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null,null);
   trust.setCertificateEntry("pace",CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(pem.getBytes("UTF-8"))));
   TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(trust);
   SSLContext tls=SSLContext.getInstance("TLSv1.3");tls.init(null,tm.getTrustManagers(),null);
   sockets=tls.getSocketFactory();pinned=pem;
  }
  HttpsURLConnection c=(HttpsURLConnection)u.openConnection(Proxy.NO_PROXY);
  c.setSSLSocketFactory(sockets);c.setInstanceFollowRedirects(false);c.setUseCaches(false);
  c.setConnectTimeout(8000);c.setReadTimeout(15000);c.setRequestMethod("POST");c.setDoOutput(true);
  c.setRequestProperty("Accept-Encoding","gzip");c.setRequestProperty("Content-Type","application/json");
  byte[] bytes=j.toString().getBytes("UTF-8");c.setFixedLengthStreamingMode(bytes.length);
  boolean reuse=false;
  try{
   try(OutputStream o=c.getOutputStream()){o.write(bytes);}
   int code=c.getResponseCode();if(code==403)throw new Denied();if(code!=200)throw new IOException();
   String encoding=c.getContentEncoding();
   if(encoding!=null&&!"gzip".equalsIgnoreCase(encoding))throw new IOException();
   JSONObject result;
   try(InputStream in=c.getInputStream()){
    result=new JSONObject(read(encoding==null?in:new java.util.zip.GZIPInputStream(in),12000000));
   }
   if(pair!=null&&(!Boolean.TRUE.equals(result.get("paired"))||!pref.edit().putString("url",url).putString("cert",pem).commit()))throw new IOException();
   reuse=op.equals("sync")&&result.optBoolean("more");
   return result;
  }finally{if(!reuse)c.disconnect();}
 }
 static String read(InputStream in,int limit)throws IOException{try(InputStream s=in;ByteArrayOutputStream b=new ByteArrayOutputStream()){byte[] buf=new byte[16384];int n;while((n=s.read(buf))!=-1){if(b.size()+n>limit)throw new IOException();b.write(buf,0,n);}return b.toString("UTF-8");}}
 synchronized void merge(JSONObject data)throws Exception{
  checkCollection(data);
  db.beginTransaction();
  try{
   Journal.merge(db,data);
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
  if(!data.optBoolean("more"))publishSummary();
  else validThrough=Math.min(validThrough,((Number)data.get("collected")).longValue()+900);
 }
 Pace load(){expireIfDue();Pace p=new Pace();try(Cursor c=db.rawQuery("SELECT * FROM usage ORDER BY t",null)){while(c.moveToNext())p.add(c.getLong(0),c.getDouble(1),c.getLong(2));}return p;}
 boolean hasMini(){
  try(android.content.res.AssetFileDescriptor asset=app.getAssets().openFd("mini.onnx")){return asset.getLength()>0;}
  catch(IOException unavailable){return false;}
 }
 float[][] mini(float[] x)throws Exception{
  java.nio.MappedByteBuffer weights;
  try(android.content.res.AssetFileDescriptor asset=app.getAssets().openFd("mini.onnx");
      FileInputStream in=asset.createInputStream()){
   weights=in.getChannel().map(java.nio.channels.FileChannel.MapMode.READ_ONLY,asset.getStartOffset(),asset.getLength());
  }
  // Only the signed, uncompressed asset is used. Retire the legacy private copy.
  new File(app.getFilesDir(),"mini1.onnx").delete();
 OrtEnvironment env=OrtEnvironment.getEnvironment();try(OrtSession.SessionOptions opts=new OrtSession.SessionOptions()){opts.setIntraOpNumThreads(2);opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);try(OrtSession session=env.createSession(weights,opts);OnnxTensor input=OnnxTensor.createTensor(env,new float[][]{x});OrtSession.Result r=session.run(Collections.singletonMap("history",input))){float[][] q=(float[][])r.get(0).getValue();for(float[] row:q)if(!(row[0]>=0&&row[1]>=row[0]&&row[2]>=row[1]&&Float.isFinite(row[2])))throw new IOException();return q;}}}
}
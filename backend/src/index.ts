import { canAccessStaffCapability, type StaffCapability } from "./permissions.ts";

export interface Env {
  DB: D1Database;
  SESSION_SECRET: string;
  IP_HASH_SECRET: string;
  GITHUB_CLIENT_ID: string;
  GITHUB_CLIENT_SECRET: string;
  GITHUB_OAUTH_REDIRECT_URI: string;
  CREATOR_GITHUB_ID?: string;
  APP_ORIGIN?: string;
}
const json = (data: unknown, status = 200) => new Response(JSON.stringify(data), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" } });
const now = () => Math.floor(Date.now()/1000);
const id = () => crypto.randomUUID();
const bytes = (n:number) => crypto.getRandomValues(new Uint8Array(n));
const b64 = (v:Uint8Array) => btoa(String.fromCharCode(...v)).replace(/\+/g,"-").replace(/\//g,"_").replace(/=+$/,"");
async function digest(value:string) { const h=await crypto.subtle.digest("SHA-256",new TextEncoder().encode(value)); return b64(new Uint8Array(h)); }
async function ipHash(req:Request,env:Env,scope:string) {
  const ip=req.headers.get("CF-Connecting-IP")?.trim();
  if(!ip || !env.IP_HASH_SECRET) return null;
  const key=await crypto.subtle.importKey("raw",new TextEncoder().encode(env.IP_HASH_SECRET),{name:"HMAC",hash:"SHA-256"},false,["sign"]);
  const mac=await crypto.subtle.sign("HMAC",key,new TextEncoder().encode(ip+"|"+scope));
  return b64(new Uint8Array(mac));
}
async function recordUserNetwork(req:Request,env:Env,userId:string) {
  const hash=await ipHash(req,env,"restriction");
  if(!hash) return;
  await env.DB.prepare("INSERT INTO user_networks(user_id,ip_hash,last_seen_at) VALUES(?,?,?) ON CONFLICT(user_id) DO UPDATE SET ip_hash=excluded.ip_hash,last_seen_at=excluded.last_seen_at").bind(userId,hash,now()).run();
}
async function isIpRestricted(req:Request,env:Env) {
  const hash=await ipHash(req,env,"restriction");
  if(!hash) return false;
  const row=await env.DB.prepare("SELECT id FROM ip_restrictions WHERE ip_hash=? AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at>?) LIMIT 1").bind(hash,now()).first<any>();
  return !!row;
}
async function rateLimit(req:Request,env:Env,scope:string,limit:number,windowSeconds=600) {
  const bucket=await ipHash(req,env,"rate:"+scope);
  if(!bucket) return true;
  const t=now(), windowStart=Math.floor(t/windowSeconds)*windowSeconds;
  const row=await env.DB.prepare("INSERT INTO rate_limits(bucket_key,window_start,request_count) VALUES(?,?,1) ON CONFLICT(bucket_key) DO UPDATE SET window_start=CASE WHEN rate_limits.window_start<? THEN excluded.window_start ELSE rate_limits.window_start END, request_count=CASE WHEN rate_limits.window_start<? THEN 1 ELSE rate_limits.request_count+1 END RETURNING request_count").bind(bucket,windowStart,windowStart,windowStart).first<any>();
  return Number(row?.request_count||0)<=limit;
}
async function passwordHash(password:string,salt:string) {
  const material=await crypto.subtle.importKey("raw",new TextEncoder().encode(password),"PBKDF2",false,["deriveBits"]);
  const bits=await crypto.subtle.deriveBits({name:"PBKDF2",salt:new TextEncoder().encode(salt),iterations:310000,hash:"SHA-256"},material,256);
  return b64(new Uint8Array(bits));
}
function validUsername(v:string) { return /^[A-Za-z0-9_]{3,24}$/.test(v); }
async function readJson(req:Request):Promise<any|null> {
  const contentType=(req.headers.get("content-type")||"").split(";",1)[0].trim().toLowerCase();
  if(contentType!=="application/json") return null;
  const declared=Number(req.headers.get("content-length")||0);
  if(declared>16*1024) return null;
  if(!req.body) return null;
  const reader=req.body.getReader(), chunks:Uint8Array[]=[];
  let total=0;
  try {
    while(true) {
      const {done,value}=await reader.read();
      if(done) break;
      total+=value.byteLength;
      if(total>16*1024) { await reader.cancel(); return null; }
      chunks.push(value);
    }
  } catch { return null; }
  const bytes=new Uint8Array(total); let offset=0;
  for(const chunk of chunks) { bytes.set(chunk,offset); offset+=chunk.byteLength; }
  try { const parsed=JSON.parse(new TextDecoder("utf-8",{fatal:true}).decode(bytes)); return parsed&&typeof parsed==="object"&&!Array.isArray(parsed)?parsed:null; }
  catch { return null; }
}
const SECURITY_HEADERS:Record<string,string> = {
  "x-content-type-options":"nosniff",
  "x-frame-options":"DENY",
  "referrer-policy":"no-referrer",
  "permissions-policy":"camera=(), microphone=(), geolocation=()",
  "content-security-policy":"default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; style-src 'unsafe-inline'",
  "x-permitted-cross-domain-policies":"none"
};
function applySecurityHeaders(headers:Headers) {
  for(const [name,value] of Object.entries(SECURITY_HEADERS)) headers.set(name,value);
  return headers;
}
function cors(req:Request,env:Env) {
  const origin=req.headers.get("Origin")||"";
  const allowed=env.APP_ORIGIN||"";
  return { "access-control-allow-origin": origin===allowed?origin:allowed, "access-control-allow-methods":"GET,POST,OPTIONS", "access-control-allow-headers":"content-type,authorization", "vary":"Origin" };
}
async function sessionUser(req:Request,env:Env) {
  const token=(req.headers.get("Authorization")||"").replace(/^Bearer\s+/i,"");
  if(!token) return null;
  const row=await env.DB.prepare("SELECT u.id,u.username,u.role,u.status,s.id AS session_id FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.token_hash=? AND s.revoked_at IS NULL AND s.expires_at>?").bind(await digest(token),now()).first<any>();
  if(!row || row.status!=="active") return null;
  return row;
}
async function audit(env:Env,actor:string|null,action:string,targetType:string|null,targetId:string|null,details:unknown={}) {
  await env.DB.prepare("INSERT INTO audit_logs(id,actor_user_id,action,target_type,target_id,details_json,created_at) VALUES(?,?,?,?,?,?,?)").bind(id(),actor,action,targetType,targetId,JSON.stringify(details),now()).run();
}
async function handler(req:Request,env:Env):Promise<Response> {
  const url=new URL(req.url), path=url.pathname;
  if(req.method==="OPTIONS") return new Response(null,{status:204,headers:cors(req,env)});
  if(path==="/health" && req.method==="GET") {
    try {
      await env.DB.prepare("SELECT 1 AS ok").first();
      return json({ok:true,service:"FED-MINAL API",database:"connected"});
    } catch {
      return json({ok:false,service:"FED-MINAL API",database:"unavailable"},503);
    }
  }
  if(await isIpRestricted(req,env)) return json({error:"Requests from this network are restricted."},403);
  const rateConfig:Record<string,{limit:number;scope:string}|undefined>={
    "/auth/register":{limit:5,scope:"register"},
    "/auth/login":{limit:10,scope:"login"},
    "/auth/github/start":{limit:10,scope:"github-start"},
    "/auth/github/callback":{limit:20,scope:"github-callback"},
    "/reports":{limit:5,scope:"reports"},
    "/appeals":{limit:2,scope:"appeals"}
  };
  const rate=rateConfig[path];
  if(rate && (req.method==="POST" || ((path==="/auth/github/start" || path==="/auth/github/callback") && req.method==="GET"))) {
    if(!await rateLimit(req,env,rate.scope,rate.limit)) return json({error:"Too many attempts. Please wait before trying again."},429);
  }
  if(path==="/auth/register" && req.method==="POST") {
    const body=await readJson(req); if(!body) return json({error:"Invalid JSON"},400);
    const username=String(body.username||"").trim(), password=String(body.password||""), confirmPassword=String(body.confirmPassword||"");
    if(!validUsername(username)||password.length<12||password.length>128) return json({error:"Use a 3–24 character username (letters, numbers, underscore) and a password of 12–128 characters."},400);
    if(password!==confirmPassword) return json({error:"Passwords do not match."},400);
    const usernameKey=username.toLowerCase(), salt=b64(bytes(16)), hash=await passwordHash(password,salt), userId=id(), t=now();
    try { await env.DB.prepare("INSERT INTO users(id,username,username_key,password_hash,password_salt,created_at,updated_at) VALUES(?,?,?,?,?,?,?)").bind(userId,username,usernameKey,hash,salt,t,t).run(); }
    catch { return json({error:"That username is unavailable."},409); }
    await recordUserNetwork(req,env,userId);
    return createSession(env,userId);
  }
  if(path==="/auth/login" && req.method==="POST") {
    const body=await readJson(req); if(!body) return json({error:"Invalid JSON"},400);
    const usernameKey=String(body.username||"").trim().toLowerCase(), password=String(body.password||"");
    if(usernameKey.length<3 || usernameKey.length>24 || password.length<12 || password.length>128) return json({error:"Invalid credentials or account unavailable."},401);
    const user=await env.DB.prepare("SELECT id,password_hash,password_salt,status FROM users WHERE username_key=?").bind(usernameKey).first<any>();
    // Run the same PBKDF2 work for unknown, passwordless, and inactive accounts
    // to reduce username/account-state timing differences.
    const candidateHash=await passwordHash(password,user?.password_salt||"FED-MINAL-invalid-account-dummy-salt");
    if(!user||!user.password_hash||user.status!=="active"||candidateHash!==user.password_hash) return json({error:"Invalid credentials or account unavailable."},401);
    await recordUserNetwork(req,env,user.id);
    return createSession(env,user.id);
  }
  if(path==="/auth/logout" && req.method==="POST") {
    const user=await sessionUser(req,env); if(!user) return json({ok:true});
    await env.DB.prepare("UPDATE sessions SET revoked_at=? WHERE id=?").bind(now(),user.session_id).run();
    await audit(env,user.id,"session.logout","session",user.session_id); return json({ok:true});
  }
  if(path==="/account" && req.method==="GET") {
    const user=await sessionUser(req,env); if(!user) return json({error:"Unauthorized"},401);
    const profile=await env.DB.prepare("SELECT github_login FROM users WHERE id=?").bind(user.id).first<any>();
    await recordUserNetwork(req,env,user.id);
    return json({id:user.id,username:user.username,role:user.role,status:user.status,github_login:profile?.github_login||null});
  }
  if(path==="/auth/github/start" && req.method==="GET") {
    if(!env.GITHUB_CLIENT_ID || !env.GITHUB_OAUTH_REDIRECT_URI) return json({error:"GitHub OAuth is not configured."},503);
    const cleanupTime=now();
    await env.DB.prepare("DELETE FROM github_oauth_states WHERE expires_at<=?").bind(cleanupTime).run();
    await env.DB.prepare("DELETE FROM github_oauth_handoffs WHERE expires_at<=?").bind(cleanupTime).run();
    const mode=url.searchParams.get("mode")==="link"?"link":"login";
    const linkedUser=mode==="link"?await sessionUser(req,env):null;
    if(mode==="link" && !linkedUser) return json({error:"Sign in before linking GitHub."},401);
    const state=b64(bytes(32)), verifier=b64(bytes(32)), flowId=b64(bytes(32)), stateHash=await digest(state), flowHash=await digest(flowId), created=now();
    await env.DB.prepare("INSERT INTO github_oauth_states(state_hash,verifier,intent,user_id,flow_hash,created_at,expires_at) VALUES(?,?,?,?,?,?,?)").bind(stateHash,verifier,mode,linkedUser?.id||null,flowHash,created,created+600).run();
    await env.DB.prepare("INSERT INTO github_oauth_handoffs(flow_hash,expires_at) VALUES(?,?)").bind(flowHash,created+600).run();
    const challenge=await digest(verifier);
    const authorize=new URL("https://github.com/login/oauth/authorize");
    authorize.searchParams.set("client_id",env.GITHUB_CLIENT_ID);
    authorize.searchParams.set("redirect_uri",env.GITHUB_OAUTH_REDIRECT_URI);
    authorize.searchParams.set("scope","read:user");
    authorize.searchParams.set("state",state);
    authorize.searchParams.set("code_challenge",challenge);
    authorize.searchParams.set("code_challenge_method","S256");
    return json({authorizationUrl:authorize.toString(),flowId,expiresIn:600});
  }
  if(path==="/auth/github/poll" && req.method==="POST") {
    if(!await rateLimit(req,env,"github-poll",450,600)) return json({error:"Too many sign-in checks. Try again later."},429);
    const body=await readJson(req), flowId=String(body?.flowId||"");
    if(!/^[A-Za-z0-9_-]{40,60}$/.test(flowId)) return json({error:"Invalid sign-in flow."},400);
    const flowHash=await digest(flowId), t=now();
    const ready=await env.DB.prepare("DELETE FROM github_oauth_handoffs WHERE flow_hash=? AND completed_at IS NOT NULL AND expires_at>? RETURNING user_id").bind(flowHash,t).first<any>();
    if(ready?.user_id) return createSession(env,String(ready.user_id));
    const pending=await env.DB.prepare("SELECT expires_at FROM github_oauth_handoffs WHERE flow_hash=?").bind(flowHash).first<any>();
    if(!pending || Number(pending.expires_at)<=t) {
      await env.DB.prepare("DELETE FROM github_oauth_handoffs WHERE flow_hash=?").bind(flowHash).run();
      return json({error:"Sign-in expired or was already completed. Start again."},410);
    }
    return json({pending:true},202);
  }
  if(path==="/auth/github/callback" && req.method==="GET") {
    const code=url.searchParams.get("code")||"", state=url.searchParams.get("state")||"";
    if(!code || !state) return json({error:"GitHub authorization was not completed."},400);
    const oauthState=await env.DB.prepare("DELETE FROM github_oauth_states WHERE state_hash=? AND expires_at>? RETURNING verifier,intent,user_id,flow_hash").bind(await digest(state),now()).first<any>();
    if(!oauthState) return json({error:"OAuth state is invalid, expired, or already used. Start again."},400);
    if(!env.GITHUB_CLIENT_ID || !env.GITHUB_CLIENT_SECRET || !env.GITHUB_OAUTH_REDIRECT_URI) return json({error:"GitHub OAuth is not configured."},503);
    const tokenResponse=await fetch("https://github.com/login/oauth/access_token",{
      method:"POST",headers:{"accept":"application/json","content-type":"application/json"},
      body:JSON.stringify({client_id:env.GITHUB_CLIENT_ID,client_secret:env.GITHUB_CLIENT_SECRET,code,redirect_uri:env.GITHUB_OAUTH_REDIRECT_URI,code_verifier:oauthState.verifier})
    });
    const tokenData=await tokenResponse.json<any>().catch(()=>null);
    if(!tokenResponse.ok || !tokenData?.access_token) return json({error:"GitHub token exchange failed."},401);
    const profileResponse=await fetch("https://api.github.com/user",{
      headers:{authorization:"Bearer "+tokenData.access_token,accept:"application/vnd.github+json","user-agent":"FED-MINAL"}
    });
    const profile=await profileResponse.json<any>().catch(()=>null);
    if(!profileResponse.ok || !profile?.id || !profile?.login) return json({error:"Could not verify the GitHub account."},401);
    const githubId=String(profile.id), githubLogin=String(profile.login);
    let user:any=null;
    if(oauthState.intent==="link") {
      user=await env.DB.prepare("SELECT id,username,role,status,password_hash FROM users WHERE id=?").bind(oauthState.user_id).first<any>();
      if(!user || user.status!=="active") return json({error:"The account to link is unavailable."},401);
      const owner=await env.DB.prepare("SELECT id FROM users WHERE github_id=?").bind(githubId).first<any>();
      if(owner && owner.id!==user.id) return json({error:"This GitHub account is already linked to another FED-MINAL account."},409);
      const role=env.CREATOR_GITHUB_ID && githubId===env.CREATOR_GITHUB_ID?"creator":user.role;
      await env.DB.prepare("UPDATE users SET github_id=?,github_login=?,role=?,updated_at=? WHERE id=?").bind(githubId,githubLogin,role,now(),user.id).run();
      await audit(env,user.id,"account.github.link","user",user.id,{githubLogin});
    } else {
      user=await env.DB.prepare("SELECT id,username,role,status FROM users WHERE github_id=?").bind(githubId).first<any>();
      if(!user) {
        const username="gh_"+githubId;
        const userId=id(), t=now(), role=env.CREATOR_GITHUB_ID && githubId===env.CREATOR_GITHUB_ID?"creator":"user";
        await env.DB.prepare("INSERT INTO users(id,username,username_key,github_id,github_login,role,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)").bind(userId,username,username.toLowerCase(),githubId,githubLogin,role,t,t).run();
        user={id:userId,username,role,status:"active"};
        await audit(env,userId,"account.github.register","user",userId,{githubLogin});
      } else if(user.status!=="active") {
        return json({error:"This FED-MINAL account is unavailable."},403);
      } else if(env.CREATOR_GITHUB_ID && githubId===env.CREATOR_GITHUB_ID && user.role!=="creator") {
        await env.DB.prepare("UPDATE users SET role='creator',updated_at=? WHERE id=?").bind(now(),user.id).run();
        user.role="creator";
      }
    }
    if(!user || user.status!=="active") return json({error:"Account unavailable."},403);
    await recordUserNetwork(req,env,user.id);
    await env.DB.prepare("UPDATE github_oauth_handoffs SET user_id=?,completed_at=? WHERE flow_hash=? AND expires_at>? AND user_id IS NULL").bind(user.id,now(),oauthState.flow_hash,now()).run();
    await audit(env,user.id,oauthState.intent==="link"?"account.github.link_session":"session.github.login","user",user.id,{githubLogin});
    return new Response("<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>FED-MINAL</title></head><body style=\"background:#080d16;color:#e7f0ff;font:16px sans-serif;padding:32px\"><h2>GitHub verification complete</h2><p>Return to FED-MINAL. You can close this browser tab.</p></body></html>",{status:200,headers:{"content-type":"text/html; charset=utf-8","cache-control":"no-store","x-content-type-options":"nosniff","referrer-policy":"no-referrer"}});
  }
  if(path==="/auth/github/unlink" && req.method==="POST") {
    const user=await sessionUser(req,env); if(!user) return json({error:"Unauthorized"},401);
    const account=await env.DB.prepare("SELECT password_hash,github_id FROM users WHERE id=?").bind(user.id).first<any>();
    if(!account?.github_id) return json({ok:true,linked:false});
    if(!account.password_hash) return json({error:"Add a password before unlinking GitHub so you do not lose access."},409);
    await env.DB.prepare("UPDATE users SET github_id=NULL,github_login=NULL,role=CASE WHEN role='creator' THEN 'user' ELSE role END,updated_at=? WHERE id=?").bind(now(),user.id).run();
    await audit(env,user.id,"account.github.unlink","user",user.id);
    return json({ok:true,linked:false});
  }
  if(path==="/appeals" && req.method==="POST") {
    const body=await readJson(req); if(!body) return json({error:"Invalid JSON"},400);
    const usernameKey=String(body.username||"").trim().toLowerCase(), password=String(body.password||""), message=String(body.message||"").trim().slice(0,2000);
    if(!usernameKey || password.length<12 || message.length<30) return json({error:"Enter your account username, password, and an appeal message of at least 30 characters."},400);
    const user=await env.DB.prepare("SELECT id,password_hash,password_salt,status FROM users WHERE username_key=?").bind(usernameKey).first<any>();
    if(!user || !user.password_hash || await passwordHash(password,user.password_salt)!==user.password_hash) return json({error:"Account details could not be verified."},401);
    if(user.status==="active") return json({error:"Appeals are only available for suspended or banned accounts."},409);
    const pending=await env.DB.prepare("SELECT id FROM account_appeals WHERE user_id=? AND status IN ('open','reviewing') LIMIT 1").bind(user.id).first<any>();
    if(pending) return json({error:"You already have an appeal awaiting review."},409);
    const appealId=id(), t=now();
    await env.DB.prepare("INSERT INTO account_appeals(id,user_id,message,created_at,updated_at) VALUES(?,?,?,?,?)").bind(appealId,user.id,message,t,t).run();
    await audit(env,user.id,"account.appeal.created","appeal",appealId);
    return json({ok:true,appealId},201);
  }
  if(path==="/reports" && req.method==="POST") {
    const reporter=await sessionUser(req,env); if(!reporter) return json({error:"Sign in to submit a report."},401);
    const body=await readJson(req); if(!body) return json({error:"Invalid JSON"},400);
    const targetId=String(body.targetUserId||"").trim();
    const targetUsername=String(body.targetUsername||"").trim().toLowerCase();
    const category=String(body.category||"").trim();
    const description=String(body.description||"").trim().slice(0,2000);
    if((!targetId && !targetUsername) || !["harassment","spam","impersonation","security","other"].includes(category) || description.length<20) return json({error:"Enter a target username, choose a valid category, and provide at least 20 characters of detail."},400);
    const target=targetId
      ? await env.DB.prepare("SELECT id FROM users WHERE id=?").bind(targetId).first<any>()
      : await env.DB.prepare("SELECT id FROM users WHERE username_key=?").bind(targetUsername).first<any>();
    if(!target) return json({error:"The reported account was not found."},404);
    if(target.id===reporter.id) return json({error:"You cannot report your own account."},400);
    const reportId=id(), t=now();
    await env.DB.prepare("INSERT INTO user_reports(id,reporter_user_id,target_user_id,category,description,created_at,updated_at) VALUES(?,?,?,?,?,?,?)").bind(reportId,reporter.id,target.id,category,description,t,t).run();
    await audit(env,reporter.id,"report.created","report",reportId,{category});
    return json({ok:true,reportId},201);
  }
  if(path.startsWith("/creator/") && req.method==="GET") {
    const actor=await sessionUser(req,env);
    const capability: StaffCapability | null =
      path==="/creator/overview" ? "dashboard.read" :
      path==="/creator/users" ? "users.read" :
      path==="/creator/reports" ? "reports.read" :
      path==="/creator/appeals" ? "appeals.review" :
      path==="/creator/audit" ? "audit.read" :
      path==="/creator/networks" ? "network.manage" :
      path==="/creator/sessions" ? "security.manage" :
      path==="/creator/staff" ? "staff.manage" : null;
    if(!actor || !capability || !canAccessStaffCapability(actor.role,capability)) return json({error:"Forbidden"},403);
    if(path==="/creator/overview") {
      const t=now(), weekAgo=t-604800;
      const users=await env.DB.prepare("SELECT COUNT(*) AS total FROM users").first<any>();
      const active=await env.DB.prepare("SELECT COUNT(*) AS total FROM users WHERE status='active'").first<any>();
      const suspended=await env.DB.prepare("SELECT COUNT(*) AS total FROM users WHERE status='suspended'").first<any>();
      const banned=await env.DB.prepare("SELECT COUNT(*) AS total FROM users WHERE status='banned'").first<any>();
      const newUsers=await env.DB.prepare("SELECT COUNT(*) AS total FROM users WHERE created_at>=?").bind(weekAgo).first<any>();
      const sessions=await env.DB.prepare("SELECT COUNT(*) AS total FROM sessions WHERE revoked_at IS NULL AND expires_at>?").bind(t).first<any>();
      const reports=await env.DB.prepare("SELECT COUNT(*) AS total FROM user_reports WHERE status IN ('open','reviewing')").first<any>();
      const appeals=await env.DB.prepare("SELECT COUNT(*) AS total FROM account_appeals WHERE status IN ('open','reviewing')").first<any>();
      return json({users:users?.total||0,active:active?.total||0,suspended:suspended?.total||0,banned:banned?.total||0,newUsers7d:newUsers?.total||0,activeSessions:sessions?.total||0,pendingReports:reports?.total||0,pendingAppeals:appeals?.total||0,generatedAt:t});
    }
    if(path==="/creator/users") {
      const q=(url.searchParams.get("q")||"").slice(0,40);
      const pattern="%"+q.replace(/[!%_]/g,"!      const q=(url.searchParams.get("q")||"").slice(0,40);
      const rows=await env.DB.prepare("SELECT id,username,role,status,created_at,github_login FROM users WHERE username LIKE ? OR id LIKE ? OR github_login LIKE ? ORDER BY created_at DESC LIMIT 100").bind("%"+q+"%","%"+q+"%","%"+q+"%").all();")+"%";
      const rows=await env.DB.prepare("SELECT id,username,role,status,created_at,github_login FROM users WHERE username LIKE ? ESCAPE '!' OR id LIKE ? ESCAPE '!' OR github_login LIKE ? ESCAPE '!' ORDER BY created_at DESC LIMIT 100").bind(pattern,pattern,pattern).all();
      return json({users:rows.results});
    }
    if(path==="/creator/reports") {
      const status=(url.searchParams.get("status")||"open").slice(0,16);
      if(!["open","reviewing","resolved","dismissed","all"].includes(status)) return json({error:"Invalid report status."},400);
      const rows=status==="all"
        ? await env.DB.prepare("SELECT r.id,r.category,r.description,r.status,r.created_at,r.updated_at,reporter.username AS reporter_username,target.username AS target_username FROM user_reports r JOIN users reporter ON reporter.id=r.reporter_user_id JOIN users target ON target.id=r.target_user_id ORDER BY r.created_at DESC LIMIT 100").all()
        : await env.DB.prepare("SELECT r.id,r.category,r.description,r.status,r.created_at,r.updated_at,reporter.username AS reporter_username,target.username AS target_username FROM user_reports r JOIN users reporter ON reporter.id=r.reporter_user_id JOIN users target ON target.id=r.target_user_id WHERE r.status=? ORDER BY r.created_at DESC LIMIT 100").bind(status).all();
      return json({reports:rows.results});
    }
    if(path==="/creator/appeals") {
      const status=(url.searchParams.get("status")||"open").slice(0,16);
      if(!["open","reviewing","approved","denied","all"].includes(status)) return json({error:"Invalid appeal status."},400);
      const query="SELECT a.id,a.message,a.status,a.created_at,a.updated_at,u.username FROM account_appeals a JOIN users u ON u.id=a.user_id ";
      const rows=status==="all"
        ? await env.DB.prepare(query+"ORDER BY a.created_at DESC LIMIT 100").all()
        : await env.DB.prepare(query+"WHERE a.status=? ORDER BY a.created_at DESC LIMIT 100").bind(status).all();
      return json({appeals:rows.results});
    }
    if(path==="/creator/audit") {
      const rows=await env.DB.prepare("SELECT action,target_type,target_id,details_json,created_at FROM audit_logs ORDER BY created_at DESC LIMIT 100").all();
      return json({events:rows.results});
    }
    if(path==="/creator/networks") {
      const rows=await env.DB.prepare("SELECT r.id,r.target_user_id,u.username,r.reason,r.created_at,r.expires_at FROM ip_restrictions r JOIN users u ON u.id=r.target_user_id WHERE r.revoked_at IS NULL AND (r.expires_at IS NULL OR r.expires_at>?) ORDER BY r.created_at DESC LIMIT 100").bind(now()).all();
      return json({restrictions:rows.results,notice:"Network restrictions can affect other people sharing the same connection. Raw IP addresses are never displayed."});
    }
    if(path==="/creator/sessions") {
      const rows=await env.DB.prepare("SELECT s.id,s.user_id,u.username,u.role,s.created_at,s.expires_at FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.revoked_at IS NULL AND s.expires_at>? AND u.role!='creator' ORDER BY s.created_at DESC LIMIT 100").bind(now()).all();
      return json({sessions:rows.results,notice:"Session records do not include device fingerprints or raw IP addresses."});
    }
    if(path==="/creator/staff") {
      const rows=await env.DB.prepare("SELECT id,username,role,status,created_at,github_login FROM users WHERE role IN ('admin','moderator') ORDER BY CASE role WHEN 'admin' THEN 0 ELSE 1 END,username COLLATE NOCASE LIMIT 100").all();
      return json({staff:rows.results,notice:"Only the Creator can view and manage staff roles."});
    }
  }
  if(path.startsWith("/creator/") && req.method==="POST") {
    const actor=await sessionUser(req,env);
    const capability: StaffCapability | null =
      path==="/creator/appeal/review" ? "appeals.review" :
      path==="/creator/report/review" ? "reports.review" :
      path==="/creator/user/status" ? "users.moderate" :
      path==="/creator/user/role" ? "staff.manage" :
      (path==="/creator/network/restrict" || path==="/creator/network/revoke") ? "network.manage" :
      path==="/creator/session/revoke" ? "security.manage" : null;
    if(!actor || !capability || !canAccessStaffCapability(actor.role,capability)) return json({error:"Forbidden"},403);
    const body=await readJson(req); if(!body) return json({error:"Invalid JSON"},400);
    if(path==="/creator/session/revoke") {
      const target=String(body.userId||"").trim(), reason=String(body.reason||"").trim().slice(0,500);
      if(!target || reason.length<10) return json({error:"Provide a target user and a reason of at least 10 characters."},400);
      if(target===actor.id) return json({error:"You cannot revoke your own session from this control."},400);
      const targetUser=await env.DB.prepare("SELECT id,role FROM users WHERE id=?").bind(target).first<any>();
      if(!targetUser) return json({error:"User not found."},404);
      if(targetUser.role==="creator") return json({error:"Creator accounts are protected."},403);
      const t=now();
      const result=await env.DB.prepare("UPDATE sessions SET revoked_at=? WHERE user_id=? AND revoked_at IS NULL AND expires_at>?").bind(t,target,t).run();
      await audit(env,actor.id,"sessions.revoked","user",target,{reason,revokedCount:result.meta.changes||0});
      return json({ok:true,revokedCount:result.meta.changes||0});
    }
    if(path==="/creator/network/restrict") {
      const target=String(body.userId||"").trim(), reason=String(body.reason||"").trim().slice(0,500);
      const durationHours=Number(body.durationHours);
      if(!target || reason.length<10 || !Number.isInteger(durationHours) || durationHours<1 || durationHours>720 || body.confirmSharedNetworkImpact!==true) return json({error:"Provide a target user, a reason of at least 10 characters, a duration from 1 to 720 hours, and confirm that this may affect other people on the same network."},400);
      const targetUser=await env.DB.prepare("SELECT id,role FROM users WHERE id=?").bind(target).first<any>();
      if(!targetUser) return json({error:"User not found."},404);
      if(targetUser.role==="creator") return json({error:"Creator accounts are protected."},403);
      const network=await env.DB.prepare("SELECT ip_hash,last_seen_at FROM user_networks WHERE user_id=?").bind(target).first<any>();
      if(!network?.ip_hash || Number(network.last_seen_at)<now()-30*86400) return json({error:"No recent network record is available for this account."},409);
      const restrictionId=id(), created=now(), expires=created+durationHours*3600;
      await env.DB.prepare("INSERT INTO ip_restrictions(id,ip_hash,actor_user_id,target_user_id,reason,expires_at,created_at) VALUES(?,?,?,?,?,?,?)").bind(restrictionId,network.ip_hash,actor.id,target,reason,expires,created).run();
      await audit(env,actor.id,"network.restricted","network_restriction",restrictionId,{targetUserId:target,durationHours,reason});
      return json({ok:true,restrictionId,expiresAt:expires,sharedNetworkWarning:true},201);
    }
    if(path==="/creator/network/revoke") {
      const restrictionId=String(body.restrictionId||"").trim(), reason=String(body.reason||"").trim().slice(0,500);
      if(!restrictionId || reason.length<5) return json({error:"Provide a restriction ID and a revocation reason of at least 5 characters."},400);
      const restriction=await env.DB.prepare("SELECT id FROM ip_restrictions WHERE id=? AND revoked_at IS NULL").bind(restrictionId).first<any>();
      if(!restriction) return json({error:"Active restriction not found."},404);
      await env.DB.prepare("UPDATE ip_restrictions SET revoked_at=? WHERE id=?").bind(now(),restrictionId).run();
      await audit(env,actor.id,"network.restriction_revoked","network_restriction",restrictionId,{reason});
      return json({ok:true});
    }
    if(path==="/creator/appeal/review") {
      const appealId=String(body.appealId||"").trim(), status=String(body.status||"").trim(), note=String(body.note||"").trim().slice(0,1000);
      if(!appealId || !["reviewing","approved","denied"].includes(status)) return json({error:"An appeal ID and valid review status are required."},400);
      const appeal=await env.DB.prepare("SELECT id,user_id,status FROM account_appeals WHERE id=?").bind(appealId).first<any>();
      if(!appeal) return json({error:"Appeal not found."},404);
      if(!["open","reviewing"].includes(appeal.status)) return json({error:"This appeal has already received a final decision."},409);
      const reviewUpdate=await env.DB.prepare("UPDATE account_appeals SET status=?,reviewer_user_id=?,review_note=?,updated_at=? WHERE id=? AND status IN ('open','reviewing')").bind(status,actor.id,note,now(),appealId).run();
      if(!(reviewUpdate.meta?.changes>0)) return json({error:"This appeal has already received a final decision."},409);
      if(status==="approved") {
        await env.DB.prepare("UPDATE users SET status='active',updated_at=? WHERE id=?").bind(now(),appeal.user_id).run();
        await env.DB.prepare("INSERT INTO moderation_actions(id,target_user_id,actor_user_id,action,reason,created_at) VALUES(?,?,?,?,?,?)").bind(id(),appeal.user_id,actor.id,"appeal_approved",note||"Account restored after appeal review.",now()).run();
      }
      await audit(env,actor.id,"appeal."+status,"appeal",appealId,{note});
      return json({ok:true});
    }
    if(path==="/creator/report/review") {
      const reportId=String(body.reportId||"").trim(), status=String(body.status||"").trim(), note=String(body.note||"").trim().slice(0,1000);
      if(!reportId || !["reviewing","resolved","dismissed"].includes(status)) return json({error:"A report ID and valid review status are required."},400);
      const report=await env.DB.prepare("SELECT id FROM user_reports WHERE id=?").bind(reportId).first<any>();
      if(!report) return json({error:"Report not found."},404);
      await env.DB.prepare("UPDATE user_reports SET status=?,reviewer_user_id=?,review_note=?,updated_at=? WHERE id=?").bind(status,actor.id,note,now(),reportId).run();
      await audit(env,actor.id,"report."+status,"report",reportId,{note});
      return json({ok:true});
    }
    if(path==="/creator/user/role") {
      const target=String(body.userId||"").trim(), role=String(body.role||"").trim(), reason=String(body.reason||"").trim().slice(0,500);
      if(!target || !["user","moderator","admin"].includes(role) || reason.length<5) return json({error:"A target, valid non-Creator role, and reason of at least 5 characters are required."},400);
      if(target===actor.id) return json({error:"You cannot change your own role."},400);
      const exists=await env.DB.prepare("SELECT id,role FROM users WHERE id=?").bind(target).first<any>();
      if(!exists) return json({error:"User not found."},404);
      if(exists.role==="creator") return json({error:"Creator accounts are protected."},403);
      await env.DB.prepare("UPDATE users SET role=?,updated_at=? WHERE id=?").bind(role,now(),target).run();
      await env.DB.prepare("UPDATE sessions SET revoked_at=? WHERE user_id=? AND revoked_at IS NULL").bind(now(),target).run();
      await env.DB.prepare("INSERT INTO moderation_actions(id,target_user_id,actor_user_id,action,reason,created_at) VALUES(?,?,?,?,?,?)").bind(id(),target,actor.id,"role_"+role,reason,now()).run();
      await audit(env,actor.id,"user.role_changed","user",target,{from:exists.role,to:role,reason});
      return json({ok:true,role,sessionsRevoked:true});
    }
    if(path==="/creator/user/status") {
      const target=String(body.userId||""), status=String(body.status||""), reason=String(body.reason||"").trim().slice(0,500);
      if(!target||!["active","suspended","banned"].includes(status)||!reason) return json({error:"A target, valid status and reason are required."},400);
      if(target===actor.id) return json({error:"You cannot change your own account status."},400);
      const exists=await env.DB.prepare("SELECT id,role FROM users WHERE id=?").bind(target).first<any>();
      if(!exists) return json({error:"User not found"},404);
      if(exists.role==="creator") return json({error:"Creator accounts are protected."},403);
      await env.DB.prepare("UPDATE users SET status=?,updated_at=? WHERE id=?").bind(status,now(),target).run();
      if(status!=="active") await env.DB.prepare("UPDATE sessions SET revoked_at=? WHERE user_id=? AND revoked_at IS NULL").bind(now(),target).run();
      await env.DB.prepare("INSERT INTO moderation_actions(id,target_user_id,actor_user_id,action,reason,created_at) VALUES(?,?,?,?,?,?)").bind(id(),target,actor.id,status,reason,now()).run();
      await audit(env,actor.id,"user."+status,"user",target,{reason}); return json({ok:true});
    }
  }
  return json({error:"Not found"},404);
}
async function createSession(env:Env,userId:string) {
  const token=b64(bytes(32)), t=now(), sessionId=id();
  await env.DB.prepare("INSERT INTO sessions(id,user_id,token_hash,created_at,expires_at) VALUES(?,?,?,?,?)").bind(sessionId,userId,await digest(token),t,t+60*60*24*30).run();
  const user=await env.DB.prepare("SELECT id,username,role,status,github_login FROM users WHERE id=?").bind(userId).first<any>();
  return json({token,expiresAt:t+60*60*24*30,user});
}
async function scheduledCleanup(env:Env) {
  const t=now(), retentionCutoff=t-30*24*60*60;
  await Promise.all([
    env.DB.prepare("DELETE FROM github_oauth_states WHERE expires_at<=?").bind(t).run(),
    env.DB.prepare("DELETE FROM github_oauth_handoffs WHERE expires_at<=?").bind(t).run(),
    env.DB.prepare("DELETE FROM sessions WHERE expires_at<=? OR (revoked_at IS NOT NULL AND revoked_at<=?)").bind(t,retentionCutoff).run(),
    env.DB.prepare("DELETE FROM rate_limits WHERE window_start<=?").bind(t-24*60*60).run(),
    env.DB.prepare("DELETE FROM user_networks WHERE last_seen_at<=?").bind(retentionCutoff).run()
  ]);
}
export default {
  async fetch(req:Request,env:Env) {
    try {
      const response=await handler(req,env);
      const headers=new Headers(response.headers);
      for(const [k,v] of Object.entries(cors(req,env))) headers.set(k,v);
      applySecurityHeaders(headers);
      return new Response(response.body,{status:response.status,headers});
    } catch {
      const headers=new Headers(cors(req,env));
      headers.set("content-type","application/json; charset=utf-8");
      headers.set("cache-control","no-store");
      applySecurityHeaders(headers);
      return new Response(JSON.stringify({error:"Internal server error"}),{status:500,headers});
    }
  },
  async scheduled(_controller:ScheduledController,env:Env,_ctx:ExecutionContext) {
    await scheduledCleanup(env);
  }
};

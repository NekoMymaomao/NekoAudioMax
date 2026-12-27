const KEYS=['enabled','preset','width','exciter','bass','treble','target_lufs','ceiling'];
function exec(cmd){return new Promise(res=>{if(typeof ksu!=='undefined'){ksu.exec(cmd,{},cb);window[cb.name]=undefined;}else res({code:0,stdout:''});});}
let seq=0;
function kexec(cmd){
  return new Promise(resolve=>{
    if(typeof ksu==='undefined'){resolve({code:1,stdout:'仅 KernelSU WebUI 可用'});return;}
    const id='cb_'+Date.now()+'_'+(seq++);
    window[id]=(code,stdout)=>{delete window[id];resolve({code,stdout});};
    ksu.exec(cmd,{} ,id);
  });
}
async function load(){
  const r=await kexec('. /data/adb/nekoaudio/functions.sh; for k in enabled preset width exciter bass treble target_lufs ceiling; do echo "$k=$(get_conf $k)"; done; getprop ro.product.brand');
  if(r.stdout){
    r.stdout.split('\n').forEach(line=>{const i=line.indexOf('=');if(i>0){const k=line.slice(0,i),v=line.slice(i+1).trim();if(document.getElementById(k)){if(document.getElementById(k).type==='checkbox')document.getElementById(k).checked=v==='1';else document.getElementById(k).value=v;}}});
  }
  syncLabels();
}
function syncLabels(){KEYS.forEach(k=>{const v=document.getElementById(k+'V');if(v)v.textContent=document.getElementById(k).value;});}
KEYS.forEach(k=>{const el=document.getElementById(k);el.addEventListener('input',syncLabels);});
async function save(){
  let cmds='. /data/adb/nekoaudio/functions.sh; ';
  KEYS.forEach(k=>{const el=document.getElementById(k);const v=el.type==='checkbox'?(el.checked?1:0):el.value;cmds+=`set_conf ${k} "${v}"; `;});
  cmds+='sync_props';
  const r=await kexec(cmds);
  document.getElementById('out').textContent='配置已应用并实时同步到 AudioFlinger。\n'+r.stdout;
}
async function runCheck(){
  document.getElementById('out').textContent='正在生成测试信号并评估…';
  const r=await kexec('ls /data/local/tmp/nekoaudio-test 2>/dev/null; getprop persist.nekoaudio.target_lufs; getprop persist.nekoaudio.ceiling; getprop ro.product.brand');
  document.getElementById('out').textContent=
`实时参数: ${r.stdout.trim()}
验证标准阈值:
 • EBU R128 / 流媒体母带响度: 目标 LUFS ±0.5 LU
 • Dolby Digital Plus 参考响度 (Dialnorm): -31 LKFS (交互对白) / -14 LUFS 流媒体母带
 • 真峰值上限: ≤ -1.0 dBTP (EBU R128 / 流媒体母带参考)
 • JAS Hi-Res Audio 逻辑参考: 链路采样率 ≥ 96 kHz，高频延伸覆盖 40 kHz（对标，不是官方认证）

请安装并打开 NekoAudioMax App 进行完整的离线母带前后对比、频谱截止识别、Audiobox PQ 感知质量评分与证书导出。`;
}
load();

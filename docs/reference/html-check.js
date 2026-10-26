
    const $ = id => document.getElementById(id);
    const phone = $('phone'), scene = $('scene'), toastEl = $('toast');
    let state = 'idle', orientation = 'portrait', sessionOrientation = 'portrait', camera = 'rear', device = 'mi13', zoom = 1;
    let preStartedAt = 0, recordStartedAt = 0, recordBaseSeconds = 0, ticker = null, toastTimer = null, focusTimer = null;
    const preferencesKey='retrocamera-ui-preferences-v1';
    const globalIds=['bufferSetting','autoSetting','micSetting','mirrorSetting','gridSetting'];
    const cameraIds=['qualitySetting','codecSetting','hdrSetting','stabilizeSetting','focusSetting'];
    const cameraProfiles={rear:{},front:{}};
    let autoPrePending=true;
    function readInput(id){const input=$(id);return input.type==='checkbox'?input.checked:input.value;}
    function writeInput(id,value){const input=$(id);if(input.type==='checkbox'&&typeof value==='boolean')input.checked=value;else if(input.tagName==='SELECT'&&[...input.options].some(option=>option.value===value))input.value=value;}
    function storeCameraProfile(){for(const id of cameraIds)cameraProfiles[camera][id]=readInput(id);}
    function loadCameraProfile(){for(const id of cameraIds)if(id in cameraProfiles[camera])writeInput(id,cameraProfiles[camera][id]);storeCameraProfile();}
    function savePreferences(){
      const values={};
      storeCameraProfile();
      for(const id of globalIds)values[id]=readInput(id);
      values.cameraProfiles=cameraProfiles;
      try{localStorage.setItem(preferencesKey,JSON.stringify(values));}catch{}
    }
    function restorePreferences(){
      try{
        const values=JSON.parse(localStorage.getItem(preferencesKey)||'null');if(!values||typeof values!=='object')return;
        for(const id of globalIds)writeInput(id,values[id]);
        if(values.cameraProfiles&&typeof values.cameraProfiles==='object'){
          for(const side of ['rear','front'])if(values.cameraProfiles[side])Object.assign(cameraProfiles[side],values.cameraProfiles[side]);
        } else for(const id of cameraIds)if(id in values)cameraProfiles.rear[id]=values[id];
        loadCameraProfile();
        if(typeof values.gridSetting!=='boolean'&&typeof values.grid==='boolean')$('gridSetting').checked=values.grid;
      }catch{}
    }
    const dialWidth = 1400;
    const zoomRange = () => camera==='rear' ? [0.6,15] : [1,10];
    const toProgress = value => {
      const [min,max]=zoomRange(),pivot=Math.min(3.2,max),share=max>pivot?.72:1;
      return value<=pivot?share*Math.log(value/min)/Math.log(pivot/min):share+(1-share)*Math.log(value/pivot)/Math.log(max/pivot);
    };
    const fromProgress = progress => {
      const [min,max]=zoomRange(),pivot=Math.min(3.2,max),share=max>pivot?.72:1,p=Math.min(1,Math.max(0,progress));
      return p<=share?min*Math.pow(pivot/min,p/share):pivot*Math.pow(max/pivot,(p-share)/(1-share));
    };
    const zoomLabel = value => Math.abs(value-Math.round(value))<.02?`${Math.round(value)}×`:`${value.toFixed(1)}×`;
    const qualityLabel = value => value.startsWith('1080p')?`1080p / ${value.slice(5)}fps`:`${value.slice(0,2)} / ${value.slice(2)}fps`;
    function updateQualityChoices(persist=true){
      const select=$('qualitySetting'),previous=select.value;
      const qualities=camera==='front'?['1080p30']:device==='mi12'?['1080p30','4K30']:['1080p30','2K30','4K30'];
      select.replaceChildren(...qualities.map(value=>new Option(qualityLabel(value),value)));
      select.value=qualities.includes(previous)?previous:'1080p30';
      if(persist)savePreferences();
    }
    function buildDial(){
      const major=camera==='rear'?[0.6,1,2,3.2,10,15]:[1,2,3.2,5,10];
      let html='';
      for(let i=0;i<=100;i++)html+=`<i class="dialTick" style="left:${i*14}px"></i>`;
      for(const value of major)html+=`<i class="dialTick major" style="left:${toProgress(value)*dialWidth}px"><em>${value}×</em></i>`;
      $('dialTrack').innerHTML=html;
      const [min,max]=zoomRange();
      document.querySelectorAll('[data-zoom]').forEach(btn=>btn.disabled=+btn.dataset.zoom<min||+btn.dataset.zoom>max);
    }
    function setZoom(value,announce=false){
      const [min,max]=zoomRange();zoom=Math.max(min,Math.min(max,value));
      $('zoomReadout').textContent=zoomLabel(zoom);
      $('zoomBadge').textContent=zoomLabel(zoom);
      $('zoomConsole').setAttribute('aria-label',`当前变焦 ${zoomLabel(zoom)}；点按倍率或在倍率钮上左右滑动`);
      $('dialTrack').style.transform=`translateX(${-toProgress(zoom)*dialWidth}px)`;
      document.querySelectorAll('[data-zoom]').forEach(btn=>btn.classList.toggle('active',Math.abs(+btn.dataset.zoom-zoom)<0.03));
      scene.style.setProperty('--pet-scale',(0.95+Math.log(Math.max(1,zoom))*0.17).toFixed(3));
      if(announce)toast(`变焦 ${zoomLabel(zoom)} · 镜头切换仅示意`);
    }
    const icons = {
      gallery:'<rect x="3" y="4" width="18" height="16" rx="3"/><circle cx="9" cy="10" r="2"/><path d="m5 18 6-5 3 2 3-4 3 3"/>',
      cancel:'<path d="M5 5l14 14M19 5 5 19"/>'
    };
    function toast(message){ toastEl.textContent=message; toastEl.classList.add('show'); clearTimeout(toastTimer); toastTimer=setTimeout(()=>toastEl.classList.remove('show'),2300); }
    function time(sec){ const n=Math.max(0,Math.floor(sec)),two=v=>String(v).padStart(2,'0');return n>=3600?`${two(Math.floor(n/3600))}:${two(Math.floor(n/60)%60)}:${two(n%60)}`:`${two(Math.floor(n/60))}:${two(n%60)}`; }
    function render(){
      phone.dataset.state=state;
      const active = state==='pre'||state==='rec';
      document.querySelectorAll('[data-flow]').forEach(x=>x.classList.toggle('selected',x.dataset.flow===(state==='saving'?'rec':state)));
      const now=Date.now();
      $('statusText').innerHTML = state==='idle'?(orientation==='landscape'?'待命<br>未预拍摄':'待命'):state==='pre'?'预拍摄中':state==='rec'?'录制中':'保存中…';
      $('edgeNote').innerHTML = orientation==='landscape'?`回溯 ${$('bufferSetting').value}<br>点击开始`:`回溯 ${$('bufferSetting').value} · 点击开始`;
      $('edgeNote').hidden=state!=='idle';
      $('statusTimer').hidden=!active;
      if(active){const seconds=state==='pre'?Math.min(parseInt($('bufferSetting').value,10),(now-preStartedAt)/1000):recordBaseSeconds+(now-recordStartedAt)/1000;$('statusTimer').textContent=time(seconds);}
      $('shutter').disabled=state==='saving';
      $('shutter').setAttribute('aria-label',state==='idle'?'开始预拍摄':state==='pre'?'开始正式录制':state==='rec'?'停止并保存':'正在保存');
      $('shutter').title=$('shutter').getAttribute('aria-label');
      $('leftAction').disabled=state==='rec'||state==='saving';
      $('leftAction').setAttribute('aria-label',state==='pre'?'取消预拍摄':'打开系统相册');
      $('leftAction').title=$('leftAction').getAttribute('aria-label');
      $('leftIcon').innerHTML=state==='pre'?icons.cancel:icons.gallery;
      $('flipBtn').disabled=active||state==='saving';
      $('torchBtn').disabled=camera==='front'||state==='saving';
      $('torchBtn').classList.toggle('active',scene.classList.contains('torch'));
      $('grid').classList.toggle('on',$('gridSetting').checked);
      document.querySelectorAll('.lockable').forEach(row=>{const locked=active||state==='saving'||row.dataset.unavailable==='true';row.classList.toggle('locked',locked);row.querySelectorAll('select,input,button').forEach(control=>control.disabled=locked);});
      document.querySelectorAll('.choiceTrigger').forEach(button=>{const select=$(button.dataset.select);button.textContent=select.selectedOptions[0]?.textContent||'不可用';});
      phone.classList.toggle('rotatedSession',active&&orientation!==sessionOrientation);
      $('qualityBadge').innerHTML=qualityLabel($('qualitySetting').value).replace(' / ','<br>');
      $('hdrBadge').hidden=!$('hdrSetting').checked;
    }
    function nextState(){
      if(state==='saving')return;
      if(state==='idle'){ state='pre'; sessionOrientation=orientation; preStartedAt=Date.now(); toast('开始预拍摄'); }
      else if(state==='pre'){ state='rec'; recordBaseSeconds=Math.min(parseInt($('bufferSetting').value,10),(Date.now()-preStartedAt)/1000);recordStartedAt=Date.now(); toast('已保留最近的画面'); }
      else { state='saving'; toast('正在保存 MP4'); setTimeout(()=>{state='idle'; render(); toast('已保存到 RetroCamera');},950); }
      render();
    }
    function cancelPre(){if(state!=='pre')return; state='idle';render();toast('已取消预拍摄，未保存视频');}
    function setOrientation(next){orientation=next;phone.classList.toggle('landscape',next==='landscape');$('portraitBtn').classList.toggle('active',next==='portrait');$('landscapeBtn').classList.toggle('active',next==='landscape');render();}
    $('portraitBtn').onclick=()=>setOrientation('portrait'); $('landscapeBtn').onclick=()=>setOrientation('landscape');
    function setDevice(next){storeCameraProfile();device=next;$('mi12Btn').classList.toggle('active',next==='mi12');$('mi13Btn').classList.toggle('active',next==='mi13');updateQualityChoices(false);loadCameraProfile();savePreferences();render();}
    $('mi12Btn').onclick=()=>setDevice('mi12');$('mi13Btn').onclick=()=>setDevice('mi13');
    $('shutter').onclick=nextState; $('volUp').onclick=nextState; $('volDown').onclick=nextState;
    document.addEventListener('keydown',e=>{if((e.key==='ArrowUp'||e.key==='ArrowDown')&&!e.repeat&&!['SELECT','INPUT'].includes(document.activeElement.tagName)){e.preventDefault();nextState();}});
    $('leftAction').onclick=()=>{if(state==='pre')cancelPre();else if(state==='idle')toast('正式应用将打开系统相册');};
    $('flipBtn').onclick=()=>{if(state!=='idle')return;storeCameraProfile();camera=camera==='rear'?'front':'rear';scene.classList.toggle('front',camera==='front');phone.classList.toggle('front-camera',camera==='front');if(camera==='front')scene.classList.remove('torch');updateQualityChoices(false);loadCameraProfile();savePreferences();buildDial();setZoom(zoom);render();toast(camera==='front'?'已切换前置镜头':'已切换后置镜头');};
    $('torchBtn').onclick=()=>{if(camera==='front')return;scene.classList.toggle('torch');render();toast(scene.classList.contains('torch')?'补光灯已开启':'补光灯已关闭');};
    let exposure=0,exposureDrag=null,skipFocusUntil=0,hideExposureTimer=null;
    scene.onpointerdown=e=>{exposureDrag={y:e.clientY,start:exposure,moved:false,id:e.pointerId};scene.setPointerCapture(e.pointerId);clearTimeout(hideExposureTimer);};
    scene.onpointermove=e=>{if(!exposureDrag||e.pointerId!==exposureDrag.id)return;const dy=e.clientY-exposureDrag.y;if(Math.abs(dy)>9)exposureDrag.moved=true;if(exposureDrag.moved){exposure=Math.max(-2,Math.min(2,exposureDrag.start-dy/80));$('exposureValue').textContent=(exposure>0?'+':'')+exposure.toFixed(1);$('exposureRuler').hidden=false;}};
    scene.onpointerup=e=>{if(exposureDrag?.moved){skipFocusUntil=Date.now()+300;hideExposureTimer=setTimeout(()=>$('exposureRuler').hidden=true,900);}exposureDrag=null;};
    scene.onpointercancel=()=>{exposureDrag=null;$('exposureRuler').hidden=true;};
    scene.onclick=e=>{if(Date.now()<skipFocusUntil)return;const box=scene.getBoundingClientRect(),ring=$('focusRing');ring.style.left=`${e.clientX-box.left}px`;ring.style.top=`${e.clientY-box.top}px`;ring.classList.remove('show');void ring.offsetWidth;ring.classList.add('show');clearTimeout(focusTimer);focusTimer=setTimeout(()=>ring.classList.remove('show'),1400);};
    let dragStart=null,hideDialTimer=null,suppressClickUntil=0;
    const closeDome=()=>{$('zoomConsole').classList.remove('dragging');$('zoomDome').setAttribute('aria-hidden','true');};
    document.querySelectorAll('[data-zoom]').forEach(btn=>btn.onclick=()=>{if(Date.now()<suppressClickUntil)return;setZoom(+btn.dataset.zoom,true);});
    $('zoomConsole').onpointerdown=e=>{
      const button=e.target.closest('button[data-zoom]');if(!button||button.disabled)return;
      clearTimeout(hideDialTimer);closeDome();dragStart={x:e.clientX,progress:toProgress(zoom),moved:false,id:e.pointerId};
      button.setPointerCapture(e.pointerId);
    };
    $('zoomConsole').onpointermove=e=>{
      if(!dragStart||e.pointerId!==dragStart.id)return;
      if(Math.abs(e.clientX-dragStart.x)>5){dragStart.moved=true;$('zoomConsole').classList.add('dragging');$('zoomDome').setAttribute('aria-hidden','false');}
      if(dragStart.moved){e.preventDefault();setZoom(fromProgress(dragStart.progress-(e.clientX-dragStart.x)/520));}
    };
    $('zoomConsole').onpointerup=e=>{
      if(!dragStart||e.pointerId!==dragStart.id)return;
      if(dragStart.moved){suppressClickUntil=Date.now()+250;toast(`当前变焦 ${zoomLabel(zoom)}`);hideDialTimer=setTimeout(closeDome,450);}
      else closeDome();
      dragStart=null;
    };
    $('zoomConsole').onpointercancel=()=>{dragStart=null;closeDome();};
    $('zoomConsole').onkeydown=e=>{if(e.key==='ArrowLeft'||e.key==='ArrowRight'){e.preventDefault();setZoom(zoom*Math.pow(1.08,e.key==='ArrowRight'?1:-1),true);}};
    $('settingsBtn').onclick=()=>{$('settingsView').classList.add('open');$('settingsView').setAttribute('aria-hidden','false');};
    $('closeSettings').onclick=()=>{$('settingsView').classList.remove('open');$('settingsView').setAttribute('aria-hidden','true');render();};
    $('settingsView').onclick=e=>{if(e.target===$('settingsView'))$('closeSettings').click();};
    function closePicker(){$('pickerView').classList.remove('open');$('pickerView').setAttribute('aria-hidden','true');}
    document.querySelectorAll('.choiceTrigger').forEach(button=>button.onclick=()=>{
      if(button.disabled)return;
      const select=$(button.dataset.select),title=button.closest('.setting').querySelector('span').firstChild.textContent.trim();
      $('pickerTitle').textContent=title;
      $('pickerOptions').replaceChildren(...[...select.options].map(option=>{
        const item=document.createElement('button');item.type='button';item.className='pickerChoice'+(option.selected?' selected':'');
        item.textContent=(option.selected?'✓  ':'    ')+option.textContent;
        item.setAttribute('aria-label',option.textContent+(option.selected?'，已选中':''));
        item.onclick=()=>{select.value=option.value;select.dispatchEvent(new Event('change',{bubbles:true}));closePicker();};
        return item;
      }));
      $('pickerView').classList.add('open');$('pickerView').setAttribute('aria-hidden','false');
    });
    $('pickerView').onclick=e=>{if(e.target===$('pickerView'))closePicker();};
    function showHelp(){const seconds=parseInt($('bufferSetting').value,10);$('helpLookback').textContent=`最近 ${seconds} 秒`;$('helpResult').textContent=`保存约 ${seconds+10} 秒 MP4`;$('helpView').classList.add('open');$('helpView').setAttribute('aria-hidden','false');try{$('skipHelp').checked=localStorage.getItem('retrocamera-skip-help')==='1';}catch{$('skipHelp').checked=false;}}
    function maybeAutoPre(){if(!autoPrePending||$('helpView').classList.contains('open'))return;autoPrePending=false;if($('autoSetting').checked&&state==='idle')nextState();}
    function closeHelp(){try{localStorage.setItem('retrocamera-skip-help',$('skipHelp').checked?'1':'0');}catch{}$('helpView').classList.remove('open');$('helpView').setAttribute('aria-hidden','true');maybeAutoPre();}
    $('openHelp').onclick=showHelp;$('closeHelp').onclick=closeHelp;$('startUsing').onclick=closeHelp;
    $('helpView').onclick=e=>{if(e.target===$('helpView'))closeHelp();};
    document.querySelectorAll('.setting select,.setting input').forEach(el=>el.addEventListener('change',()=>{savePreferences();render();}));
    updateQualityChoices(false);restorePreferences();buildDial();setZoom(1);
    ticker=setInterval(()=>{if(state==='pre'||state==='rec')render();},300);
    if(new URLSearchParams(location.search).get('layout')==='landscape')setOrientation('landscape');
    render();
    try{if(!new URLSearchParams(location.search).has('preview')&&localStorage.getItem('retrocamera-skip-help')!=='1')showHelp();}catch{}
    maybeAutoPre();
  

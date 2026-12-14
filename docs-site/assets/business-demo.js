(() => {
  "use strict";
  const byId = id => document.getElementById(id);
  const rows = [
    {name:"Aster Industrial",id:"CUS-1048",segment:"Manufacturing",risk:"high",overdue:24800,cases:2,next:"Account review"},
    {name:"Northstar Health",id:"CUS-2091",segment:"Healthcare",risk:"high",overdue:12500,cases:3,next:"Resolve open cases"},
    {name:"Cedar & Co.",id:"CUS-3177",segment:"Retail",risk:"medium",overdue:5500,cases:2,next:"Payment follow-up"},
    {name:"Harbour Logistics",id:"CUS-4012",segment:"Logistics",risk:"medium",overdue:0,cases:2,next:"Support check-in"},
    {name:"Summit Energy",id:"CUS-5520",segment:"Energy",risk:"low",overdue:0,cases:0,next:"Routine review"},
    {name:"Bluebird Foods",id:"CUS-6381",segment:"Food services",risk:"high",overdue:9100,cases:0,next:"Credit review"},
    {name:"Orchard Systems",id:"CUS-7024",segment:"Technology",risk:"low",overdue:1800,cases:1,next:"Invoice reminder"}
  ];
  const money = value => new Intl.NumberFormat("en-US",{style:"currency",currency:"USD",maximumFractionDigits:0}).format(value);
  const activeSources = () => Array.from(document.querySelectorAll(".bd-source:checked")).map(x=>x.value);
  const renderCustomers = () => {
    const body=byId("bd-customer-rows");
    if(!body) return;
    const sources=activeSources(), hasCrm=sources.includes("crm"), hasFinance=sources.includes("finance"), hasSupport=sources.includes("support");
    const risk=byId("bd-risk").value, overdue=byId("bd-overdue").checked, support=byId("bd-support").checked, query=byId("bd-search").value.trim().toLowerCase();
    let matches=hasCrm?rows.filter(r=>(risk==="all"||r.risk===risk)&&(!query||r.name.toLowerCase().includes(query)||r.id.toLowerCase().includes(query))):[];
    if(hasFinance&&overdue) matches=matches.filter(r=>r.overdue>0);
    if(hasSupport&&support) matches=matches.filter(r=>r.cases>0);
    const totalOverdue=hasFinance?matches.reduce((n,r)=>n+r.overdue,0):null;
    const totalCases=hasSupport?matches.reduce((n,r)=>n+r.cases,0):null;
    body.innerHTML="";
    matches.forEach(r=>{
      const tr=document.createElement("tr");
      const cells=[
        `<span class="bd-customer-name">${r.name}</span><span class="bd-customer-sub">${r.id} · ${r.segment}</span>`,
        `<span class="bd-risk ${r.risk}">${r.risk[0].toUpperCase()+r.risk.slice(1)}</span>`,
        hasFinance?money(r.overdue):"Not connected",
        hasSupport?String(r.cases):"Not connected",
        `<span class="bd-next">${hasFinance&&hasSupport?r.next:"Partial view"}</span>`
      ];
      cells.forEach((value,i)=>{const td=document.createElement("td");td.innerHTML=value;tr.appendChild(td);});
      body.appendChild(tr);
    });
    byId("bd-result-count").textContent=`${matches.length} ${matches.length===1?"matching customer":"matching customers"}`;
    byId("bd-kpi-count").textContent=hasCrm?String(matches.length):"—";
    byId("bd-kpi-balance").textContent=hasFinance?money(totalOverdue):"—";
    byId("bd-kpi-cases").textContent=hasSupport?String(totalCases):"—";
    byId("bd-empty").hidden=matches.length!==0;
    if(matches.length===0) byId("bd-empty").textContent=hasCrm?"No customers match these filters. Try broadening the view or reconnecting a source domain.":"Customer records are unavailable because the CRM domain is disconnected.";
    byId("bd-incomplete").hidden=sources.length===3;
    const missing=[!hasCrm?"CRM customer records":null,!hasFinance?"Finance invoice records":null,!hasSupport?"Support case records":null].filter(Boolean);
    let note=missing.length?`${missing.join(", ")} ${missing.length===1?"is":"are"} unavailable. `:"";
    if(!hasFinance&&overdue) note+="The overdue-invoice filter is not applied. ";
    if(!hasSupport&&support) note+="The unresolved-support filter is not applied. ";
    byId("bd-incomplete-text").textContent=note;
    byId("bd-source-note").textContent=sources.length===3?"All three domains are connected. Results are combined for this demonstration.":`${sources.length} of 3 domains connected. Missing source data is not inferred.`;
    byId("bd-result-title").textContent=sources.length===3?"Customers needing attention":"Available customer information";
  };
  ["bd-risk","bd-overdue","bd-support","bd-search"].forEach(id=>byId(id)?.addEventListener("input",renderCustomers));
  document.querySelectorAll(".bd-source").forEach(x=>x.addEventListener("change",renderCustomers));
  byId("bd-reset")?.addEventListener("click",()=>{byId("bd-risk").value="all";byId("bd-overdue").checked=true;byId("bd-support").checked=true;byId("bd-search").value="";document.querySelectorAll(".bd-source").forEach(x=>x.checked=true);renderCustomers();});

  const defaults={volume:500,inputPrice:2.5,outputPrice:10,days:30,directIn:4200,directOut:1200,ledIn:900,ledOut:350};
  const readNumber=(id,fallback,min=0,max=10000000)=>{const n=Number(byId(id)?.value);return Number.isFinite(n)?Math.min(max,Math.max(min,n)):fallback;};
  const fmtMoney=n=>new Intl.NumberFormat("en-US",{style:"currency",currency:"USD",maximumFractionDigits:n<100?2:0}).format(n);
  const fmtTokens=n=>{if(n>=1e9)return `${(n/1e9).toFixed(2)}B`;if(n>=1e6)return `${(n/1e6).toFixed(1)}M`;if(n>=1e3)return `${(n/1e3).toFixed(1)}K`;return Math.round(n).toLocaleString("en-US");};
  const updateEconomics=()=>{
    const v=readNumber("bd-volume",defaults.volume,1,1000000),days=readNumber("bd-days",defaults.days,1,31),ip=readNumber("bd-input-price",defaults.inputPrice,0,10000),op=readNumber("bd-output-price",defaults.outputPrice,0,10000);
    const di=readNumber("bd-direct-in",defaults.directIn),doo=readNumber("bd-direct-out",defaults.directOut),li=readNumber("bd-led-in",defaults.ledIn),loo=readNumber("bd-led-out",defaults.ledOut);
    const tasks=v*days, directInput=di*tasks,directOutput=doo*tasks,ledInput=li*tasks,ledOutput=loo*tasks;
    const directTokens=directInput+directOutput,ledTokens=ledInput+ledOutput;
    const directCost=(directInput*ip+directOutput*op)/1e6,ledCost=(ledInput*ip+ledOutput*op)/1e6;
    const reduction=directTokens===0?0:(1-ledTokens/directTokens)*100,degree=Math.max(0,Math.min(100,reduction)),maxTokens=Math.max(directTokens,ledTokens,1);
    byId("bd-token-saving").textContent=`${reduction>=0?"":"−"}${Math.abs(reduction).toFixed(1)}%`;
    byId("bd-ring-value").textContent=`${Math.round(degree)}%`;
    byId("bd-saving-ring").style.background=`conic-gradient(#63d6b2 0deg ${degree*3.6}deg,#263852 ${degree*3.6}deg 360deg)`;
    byId("bd-direct-cost").textContent=fmtMoney(directCost);byId("bd-led-cost").textContent=fmtMoney(ledCost);
    byId("bd-direct-tokens").textContent=`${fmtTokens(directTokens)} tokens / month`;
    byId("bd-led-tokens").textContent=`${fmtTokens(ledTokens)} tokens / month`;
    byId("bd-direct-bar").style.width=`${directTokens/maxTokens*100}%`;byId("bd-led-bar").style.width=`${ledTokens/maxTokens*100}%`;
    const difference=directCost-ledCost;
    byId("bd-monthly-saving").textContent=fmtMoney(Math.abs(difference));
    byId("bd-monthly-saving").style.color=difference>=0?"#73dcb8":"#f3c879";
    const foot=byId("bd-monthly-saving").nextElementSibling;
    foot.textContent=difference>=0?"illustrative monthly model-cost reduction":"illustrative monthly model-cost increase";
    byId("bd-calc-note").textContent=`${tasks.toLocaleString("en-US")} tasks per month × your per-task token assumptions × your model prices. Model-token costs only; no infrastructure or API costs included.`;
  };
  ["bd-volume","bd-input-price","bd-output-price","bd-days","bd-direct-in","bd-direct-out","bd-led-in","bd-led-out"].forEach(id=>byId(id)?.addEventListener("input",updateEconomics));
  byId("bd-econ-reset")?.addEventListener("click",()=>{Object.entries(defaults).forEach(([key,value])=>{const map={volume:"bd-volume",inputPrice:"bd-input-price",outputPrice:"bd-output-price",days:"bd-days",directIn:"bd-direct-in",directOut:"bd-direct-out",ledIn:"bd-led-in",ledOut:"bd-led-out"};byId(map[key]).value=value;});updateEconomics();});
  renderCustomers();updateEconomics();
})();

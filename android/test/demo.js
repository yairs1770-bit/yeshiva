// Sample data and a pretend Firebase, for the automatic check only. Nothing here reaches the real data.
(()=>{
const names='אברהם כהן,יצחק לוי,יעקב ישראלי,משה פרידמן,אהרן גולדברג,דוד רוזנברג,שלמה וייס,יוסף חיים שטרנברג,בנימין קליין,ראובן שפירא,שמעון ברגר,נפתלי הורוביץ,אשר זילבר,מנחם מנדל אייזנברג'.split(',');
function sample(one){const d=n=>{const t=new Date();t.setDate(t.getDate()-n);return new Date(t-t.getTimezoneOffset()*6e4).toISOString().slice(0,10)};
 const students=names.map((name,i)=>({id:'s'+i,name})),attendance={},locks={};
 for(let n=1;n<45;n++){const iso=d(n);attendance[iso]={};students.forEach((s,i)=>{const e=k=>{const r=(i*7+n*3+k*5)%17;return{arrived:r>1,late:r==5||r==9,minutesLate:r==5?10:r==9?5:null,noteType:r==11&&n%3==0?'good':r==1&&n%4==0?'bad':null,noteText:r==11&&n%3==0?'השתתף יפה בשיעור':r==1&&n%4==0?'לא הביא מחברת':''}};attendance[iso][s.id]={l1:e(0),l2:e(1)}});}
 const sc=k=>Object.fromEntries(students.filter((_,i)=>(i+k)%9).map((s,i)=>[s.id,70+(i*7+k*11)%31])),ef=Object.fromEntries(students.slice(0,8).map((s,i)=>[s.id,['טובה','מצוינת','בינונית'][i%3]]));
 const exams=[0,1,2,3].map(k=>({id:'x'+k,title:'מבחן '+['ראשון','שני','שלישי','רביעי'][k],date:d(40-k*10),scores:sc(k),effort:ef,...(k==3?{hasNotebook:true,notebook:{s0:5,s1:3}}:{})}));
 return{activeClassId:'c1',holidaysCache:{2026:[],2027:[],2025:[]},classes:{c1:{name:'שיעור א',lessonsPerDay:2,students,attendance,exams,dayOverrides:{},locks,parentMeetings:[{id:'m1',date:d(12),notes:{s0:'תלמיד מצטיין',s2:'צריך חיזוק בקריאה'}}]},c2:{name:'שיעור ב',lessonsPerDay:1,students:students.slice(0,5).map(s=>({...s,id:'b'+s.id})),attendance:{},exams:[],dayOverrides:{}}}}}
window.__USER = true; window.__DATA = sample();
})();
(()=>{let cb,store=window.__DATA;window.__writes=0;const snap=()=>({exists:!!store,data:()=>JSON.parse(JSON.stringify(store)),metadata:{fromCache:false}});
const ref={onSnapshot(f){cb=f;if(window.__USER)setTimeout(()=>f(snap()),60);return()=>{}},set(d){window.__writes++;store=JSON.parse(JSON.stringify(d));return Promise.resolve()}};
const fs=()=>({collection:()=>({doc:()=>ref}),enablePersistence:()=>Promise.resolve(),settings(){}});fs.FieldValue={};
const A={currentUser:window.__USER?{email:'demo@example.com'}:null,onAuthStateChanged(f){setTimeout(()=>f(A.currentUser),20)},signInWithPopup:async()=>({credential:{idToken:'TOK'}}),signInWithCredential:async()=>{A.currentUser={email:'demo@example.com'}},signOut(){}};
const auth=()=>A;auth.GoogleAuthProvider=function(){this.setCustomParameters=()=>{}};auth.GoogleAuthProvider.credential=t=>t;window.__store=()=>store;
window.firebase={initializeApp(){},firestore:fs,auth};})();
// how long each part of the opening took, for the check's log
addEventListener('load',()=>setTimeout(()=>{const t=n=>Math.round(n),nav=performance.getEntriesByType('navigation')[0];
console.log('KITA '+JSON.stringify({ready:window.__ready,html:t(nav.responseEnd),dom:t(nav.domContentLoadedEventEnd),load:t(nav.loadEventEnd),paint:performance.getEntriesByType('paint').map(p=>t(p.startTime)),res:performance.getEntriesByType('resource').map(r=>[r.name.replace(/^https?:..([^/]*).*?([^/]{0,24})$/,'$1 $2'),t(r.startTime),t(r.responseEnd)])}))},3000));
new MutationObserver((_,o)=>{if(document.documentElement.classList.contains('app-ready')){window.__ready=Math.round(performance.now());o.disconnect()}}).observe(document.documentElement,{attributes:true});

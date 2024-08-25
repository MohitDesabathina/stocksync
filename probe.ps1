param([ValidateSet('evidence','target')][string]$Capture='evidence')
$ErrorActionPreference='Stop'
$run=[guid]::NewGuid().ToString('N')
$env:JAVA_TOOL_OPTIONS="-Dstock.probe=true -Dstock.testId=$run"
$id=[guid]::NewGuid().ToString()
foreach($round in 1,2){
 $start=Get-Date
 $log="evidence\$run-$round.log"
 $psi=New-Object System.Diagnostics.ProcessStartInfo
 $psi.FileName=$env:ComSpec
 $psi.Arguments="/d /c run.bat > $log 2>&1"
 $psi.WorkingDirectory=$pwd.Path
 $psi.UseShellExecute=$false
 $psi.CreateNoWindow=$true
 $proc=[Diagnostics.Process]::Start($psi)
 $signal=$null
 try {
  for($i=0;$i -lt 180;$i++){
   if($proc.HasExited){Get-Content $log -Tail 20; throw 'Launcher exited'}
   $signal=Get-ChildItem .runtime -Filter "probe-$run-*" | Where-Object {$_.LastWriteTime -gt $start -and $_.Name -match '^probe-[a-f0-9]+-\d+$' -and $_.Length} | Select-Object -First 1
   if($signal){break}
   Start-Sleep -Milliseconds 500
  }
  if(!$signal){throw 'Startup timeout'}
  $url="http://127.0.0.1:$(Get-Content $signal.FullName)"
  function Send-Stock($path,$data=@{}){
    Invoke-RestMethod "$url/api/$path" -Method Post -Headers @{'X-Lab'='local'} -ContentType application/json -Body ($data | ConvertTo-Json)
  }
  $order=@{id=$id;qty=7;sku='K01';channel='Market'}
  Send-Stock reserve $order | Out-Null
  if($round -eq 1){
   Send-Stock reserve @{id=[guid]::NewGuid().ToString();qty=5;sku='K01';channel='Store'} | Out-Null
   Send-Stock deliver/5
   Send-Stock deliver/2
   Send-Stock deliver/5
   try{Send-Stock reserve @{id=[guid]::NewGuid().ToString();qty=0;sku='K01';channel='Web'};throw 'Invalid input accepted'}catch{if([int]$_.Exception.Response.StatusCode -ne 400){throw}}
  }
  $d=Invoke-RestMethod "$url/api/state"
  if($d.pending -ne 4 -or $d.sales.Count -ne 2 -or $d.products[0].available -ne 28){throw 'state mismatch'}
  Write-Output "Round $round 2 holds, 4 pending deliveries, 28 available"
  if($round -eq 2){
   Send-Stock drain
   $d=Invoke-RestMethod "$url/api/state"
   if($d.pending -ne 0 -or ($d.replicas|Where-Object {!$_.synced})){throw 'replica mismatch'}
   Send-Stock reserve @{id=[guid]::NewGuid().ToString();qty=8;sku='M02';channel='Web'}|Out-Null
  }
  if($round -eq 2){
   foreach($mode in 'light','dark'){
    $edge='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
    $argsList="--headless --disable-gpu --disable-background-networking --no-first-run --user-data-dir=""$pwd\.runtime\$run-$mode"" --window-size=1400,950 --virtual-time-budget=3000 --screenshot=""$pwd\$Capture\$mode.png"" $url/#$mode"
    $browser=Start-Process -FilePath $edge -WindowStyle Hidden -ArgumentList $argsList -PassThru
    if(!$browser.WaitForExit(30000) -or !(Test-Path "$Capture/$mode.png")){throw 'Capture failed'}
   }
  }
 } finally {
  if($signal){New-Item -ItemType File ($signal.FullName+'.stop') | Out-Null}
  if(!$proc.WaitForExit(30000)){throw 'Shutdown timeout'}
  Write-Output "Launcher exit $($proc.ExitCode) in $(((Get-Date)-$start).TotalSeconds)s $log"
  if($proc.ExitCode -ne 0){throw 'Launcher failed'}
 }
}

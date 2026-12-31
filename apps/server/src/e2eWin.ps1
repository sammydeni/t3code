param($tmp)
$ErrorActionPreference = 'Continue'; $ProgressPreference = 'SilentlyContinue'
"cards before: " + ((Get-CimInstance Win32_SoundDevice | % Name) -join ', ')
Set-Service AudioEndpointBuilder -StartupType Automatic; Set-Service Audiosrv -StartupType Automatic; Start-Service AudioEndpointBuilder, Audiosrv
Install-Module AudioDeviceCmdlets -Force -Scope CurrentUser; Import-Module AudioDeviceCmdlets
$i = 0
foreach ($u in 'https://download.vb-audio.com/Download_CABLE/VBCABLE_Driver_Pack45.zip', 'https://download.vb-audio.com/Download_CABLE/HiFiCableAsioBridgeSetup_v1007.zip') {
  $i++; $d = Join-Path $tmp "vb$i"; Invoke-WebRequest $u -OutFile "$d.zip"; Expand-Archive "$d.zip" $d -Force
  $e = Get-ChildItem $d -Recurse -Filter *.exe | ? { $_.Name -match 'Setup' -and ($_.Name -match 'x64' -or $i -eq 2) } | Select -First 1
  Get-ChildItem $d -Recurse -Filter *.cat | % { $c = (Get-AuthenticodeSignature $_.FullName).SignerCertificate; if ($c) { $s = New-Object System.Security.Cryptography.X509Certificates.X509Store 'TrustedPublisher', 'LocalMachine'; $s.Open('ReadWrite'); $s.Add($c); $s.Close() } }
  $p = Start-Process $e.FullName '-i','-h' -PassThru -WorkingDirectory $e.DirectoryName; if (-not $p.WaitForExit(90000)) { "$($e.Name) still open, stopped"; $p.Kill() } else { "$($e.Name) exit $($p.ExitCode)" }
}
Start-Sleep 5; Restart-Service Audiosrv -Force; Start-Sleep 3
$l = @(Get-AudioDevice -List | ? Type -eq 'Playback' | % Name); "playback: " + ($l -join ' | ')
ConvertTo-Json @($l) | Set-Content (Join-Path $tmp 'devices.json')
"python " + (python --version); python -m pip install --quiet --disable-pip-version-check soundcard numpy 2>&1 | Select -Last 2
python -c "import soundcard as sc; print('loopbacks', [x.name for x in sc.all_microphones(include_loopback=True) if x.isloopback])" 2>&1 | Select -Last 3

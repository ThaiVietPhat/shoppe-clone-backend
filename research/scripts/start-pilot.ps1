$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Set-Location $repo
$runtime = Join-Path $repo 'target/research-s3'
New-Item -ItemType Directory -Force $runtime | Out-Null
$envPath = Join-Path $repo 'research/data/pilot/.env.runtime'
$composePath = Join-Path $repo 'research/config/pilot-compose.yml'
$jar = Join-Path $repo 'target/shopee-monolith-0.0.1-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    throw 'Build the verified application JAR with Maven before starting the pilot.'
}
if (-not (Test-Path -LiteralPath $envPath)) {
    docker volume inspect shoppe-s3-pilot_pilot-postgres 2>$null | Out-Null
    if ($LASTEXITCODE -eq 0) {
        throw 'The pilot database volume already exists. Restore its original ignored .env.runtime file before restarting.'
    }
    $dbPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(20))
    $sellerPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(20))
    @("RESEARCH_DB_PASSWORD=$dbPassword", "RESEARCH_SELLER_PASSWORD=$sellerPassword") |
        Set-Content -LiteralPath $envPath -Encoding utf8
}

foreach ($file in @((Join-Path $repo '.env'), $envPath)) {
    foreach ($line in [IO.File]::ReadAllLines($file)) {
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') {
            $key = $Matches[1]
            $value = $Matches[2].Trim()
            if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
                ($value.StartsWith("'") -and $value.EndsWith("'"))) {
                $value = $value.Substring(1, $value.Length - 2)
            }
            [Environment]::SetEnvironmentVariable($key, $value, 'Process')
        }
    }
}

docker compose -p shoppe-s3-pilot -f $composePath --env-file $envPath up -d --wait
if ($LASTEXITCODE -ne 0) { throw 'Could not start the isolated pilot services.' }

$occupied = Get-NetTCPConnection -State Listen -LocalPort 18080 -ErrorAction SilentlyContinue | Select-Object -First 1
if ($occupied) {
    $pidPath = Join-Path $runtime 'backend.pid'
    $running = Get-CimInstance Win32_Process -Filter "ProcessId=$($occupied.OwningProcess)" -ErrorAction SilentlyContinue
    if ($running -and $running.CommandLine -like '*--server.port=18080*' -and $running.CommandLine -like '*shopee-monolith-0.0.1-SNAPSHOT.jar*') {
        $response = Invoke-WebRequest -Uri 'http://127.0.0.1:18080/api/search/products?size=1' -TimeoutSec 10
        if ($response.StatusCode -eq 200) {
            $occupied.OwningProcess | Set-Content -LiteralPath $pidPath
            'Pilot backend is already ready on port 18080.'
            exit 0
        }
    }
    throw 'Port 18080 is occupied by a process not confirmed as the pilot backend.'
}

$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:15433/shopee_research_s3'
$env:SPRING_DATASOURCE_USERNAME = 'research'
$env:SPRING_DATASOURCE_PASSWORD = $env:RESEARCH_DB_PASSWORD
$env:SPRING_DATA_REDIS_HOST = '127.0.0.1'
$env:SPRING_DATA_REDIS_PORT = '16379'
$env:SPRING_ELASTICSEARCH_URIS = 'http://127.0.0.1:19200'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:APP_SEARCH_REINDEX_ELASTICSEARCH_ON_STARTUP = 'false'

$argsForJava = @('-jar', 'target/shopee-monolith-0.0.1-SNAPSHOT.jar', '--spring.profiles.active=local', '--server.port=18080')
$backend = Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $argsForJava -WorkingDirectory $repo -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runtime 'pilot-backend.log') -RedirectStandardError (Join-Path $runtime 'pilot-backend.err.log')
$backend.Id | Set-Content -LiteralPath (Join-Path $runtime 'backend.pid')
for ($i = 0; $i -lt 60; $i++) {
    if ($backend.HasExited) {
        throw "Pilot backend exited with code $($backend.ExitCode). See target/research-s3/pilot-backend.log."
    }
    try {
        $response = Invoke-WebRequest -Uri 'http://127.0.0.1:18080/api/search/products?size=1' -TimeoutSec 5
        if ($response.StatusCode -eq 200) {
            "Pilot backend ready on 18080 (PID $($backend.Id))."
            exit 0
        }
    } catch {}
    Start-Sleep -Seconds 2
}
throw 'Pilot backend readiness timed out.'

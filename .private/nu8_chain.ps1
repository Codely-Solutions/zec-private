$ErrorActionPreference='Stop'
$client=[System.Net.Http.HttpClient]::new();$client.Timeout=[TimeSpan]::FromSeconds(12)
function Get-PublicChainFrame([string]$method,[byte[]]$body){
$request=[System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Post,"https://zec.rocks:443/cash.z.wallet.sdk.rpc.CompactTxStreamer/$method")
$request.Version=[version]'2.0';$request.VersionPolicy='RequestVersionExact'
$request.Headers.TE.ParseAdd('trailers')
$request.Content=[System.Net.Http.ByteArrayContent]::new([byte[]](@(0,0,0,0,$body.Length)+$body))
$request.Content.Headers.ContentType=[System.Net.Http.Headers.MediaTypeHeaderValue]::new('application/grpc')
$response=$client.SendAsync($request).GetAwaiter().GetResult();$response.EnsureSuccessStatusCode()|Out-Null
$b=$response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
if(($response.TrailingHeaders.GetValues("grpc-status") -join '') -ne '0' -or $b.Length -lt 6 -or $b[0] -ne 0 -or [Net.IPAddress]::NetworkToHostOrder([BitConverter]::ToInt32($b,1)) -ne $b.Length-5){throw 'Invalid gRPC response'}
return ,$b
}
function Read-Varint([byte[]]$data,[ref]$offset){
[long]$value=0
for($shift=0;$shift -lt 63;$shift+=7){
if($offset.Value -ge $data.Length){throw 'Invalid varint'}
$part=$data[$offset.Value];$offset.Value+=1
$value=$value -bor ([long]($part -band 127) -shl $shift)
if($part -lt 128){return $value}
}
throw 'Oversized varint'
}
function Read-Fields([byte[]]$frame){
$i=5;$fields=@{}
while($i -lt $frame.Length){
$tag=Read-Varint $frame ([ref]$i)
$key=[int]($tag -shr 3)
switch($tag -band 7){
0 {$fields[$key]=Read-Varint $frame ([ref]$i)}
2 {$len=Read-Varint $frame ([ref]$i);if($i+$len -gt $frame.Length){throw 'Truncated field'};$fields[$key]=[byte[]]::new($len);[array]::Copy($frame,[int]$i,$fields[$key],0,[int]$len);$i+=$len}
default {throw 'Unhandled field'}
}
}
return $fields
}
try{
$stage='light-info'
$info=Read-Fields (Get-PublicChainFrame GetLightdInfo @())
if([Text.Encoding]::ASCII.GetString($info[4]) -ne 'main'){throw 'Unexpected network'}
$branch=[Text.Encoding]::ASCII.GetString($info[6])
$stage='light-tip'
$tip=Read-Fields (Get-PublicChainFrame GetLatestBlock @())
$stage='explorer-tip'
$other=(Invoke-RestMethod https://api.blockchair.com/zcash/stats -TimeoutSec 15).data
$height=[math]::Min([long]3685000,[math]::Min([long]$tip[1],[long]$other.best_block_height))
if($height -lt 1){throw "Invalid tip"}
$encoded=@(8)
for($v=$height;$v -ge 128;$v=$v -shr 7){$encoded+=128+($v -band 127)}
$encoded+=$v
$stage='light-block'
$block=Read-Fields (Get-PublicChainFrame GetBlock $encoded)
if($block[2] -ne $height -or $block[3].Length -ne 32){throw 'Incorrect block'}
[array]::Reverse($block[3])
$hash=[Convert]::ToHexString($block[3]).ToLowerInvariant()
$stage='explorer-block'
$bc=(Invoke-RestMethod "https://api.blockchair.com/zcash/dashboards/block/$height" -TimeoutSec 15).data."$height".block
[ordered]@{height=$height; hash=$hash; other_hash=$bc.hash; light_tip=$tip[1]; other_tip=$other.best_block_height; branch=$branch} | ConvertTo-Json -Compress
}catch{
    # Only emit a local stage and optional HTTP status. Never copy remote errors into the report.
    $code=[int]$_.Exception.Response.StatusCode
    if(!$code){$code=[int]$_.Exception.GetBaseException().StatusCode}
    [Console]::Error.WriteLine("chain $stage $code")
    exit 1
}finally{$client.Dispose()}

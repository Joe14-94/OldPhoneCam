# Cree les messages parles d'OldPhoneCam avec la voix francaise de Windows, hors ligne.
Add-Type -AssemblyName System.Speech
$s = New-Object System.Speech.Synthesis.SpeechSynthesizer
$s.SelectVoice('Microsoft Hortense Desktop')
$f = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
$textes = @{
  filme  = 'Attention. Vous ' + [char]0xEA + 'tes film' + [char]0xE9 + ' et enregistr' + [char]0xE9 + '. Quittez les lieux imm' + [char]0xE9 + 'diatement.'
  police = 'Attention. Vous ' + [char]0xEA + 'tes film' + [char]0xE9 + '. La police a ' + [char]0xE9 + 't' + [char]0xE9 + ' appel' + [char]0xE9 + 'e et elle est en route.'
}
foreach ($n in $textes.Keys) {
  $s.SetOutputToWaveFile("$PSScriptRoot\app\src\main\assets\voix\$n.wav", $f)
  $s.Speak($textes[$n]); $s.SetOutputToNull()
}

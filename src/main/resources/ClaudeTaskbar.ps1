# ==========================================================
#  ClaudeTaskbar.ps1 - show Claude usage "28-56" next to the clock
#  Data: Claude Code login (~/.claude/.credentials.json)
#  Right-click: Refresh / Reset position / Exit.  Drag with left mouse to move.
# ==========================================================

# ---------- SETTINGS (edit freely) ----------
$FontName    = 'Segoe UI'        # font, e.g. 'Consolas', 'Arial', 'Segoe UI Semibold'
$FontSize    = 12                # font size (pt)
$TextColor   = '#FFFFFF'         # normal text color
$WarnColor   = '#FFA000'         # color when usage >= $WarnAt
$DangerColor = '#FF5050'         # color when usage >= $DangerAt
$BackColor   = '#1C1C1C'         # background (match your taskbar color)
$WarnAt      = 75
$DangerAt    = 90
$Separator   = '-'               # e.g. '-', ' | ', ' / '
$ShowPercent = $false            # $true => "28%-56%"
$OffsetRight = 230               # default distance (px) from right edge of screen
$RefreshSec  = 120               # refresh interval (seconds)
# --------------------------------------------

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
Add-Type @"
using System; using System.Runtime.InteropServices;
public static class CTWin32 {
  [DllImport("user32.dll")]
  public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
}
"@

$configDir = if ($env:CLAUDE_CONFIG_DIR) { $env:CLAUDE_CONFIG_DIR } else { Join-Path $env:USERPROFILE '.claude' }
$credPath  = Join-Path $configDir '.credentials.json'
$stateDir  = Join-Path $env:APPDATA 'ClaudeTaskbar'
$posFile   = Join-Path $stateDir 'position.txt'
New-Item -ItemType Directory -Force -Path $stateDir | Out-Null

function C($hex) { [System.Drawing.ColorTranslator]::FromHtml($hex) }

function Get-Usage {
    $cred  = Get-Content $credPath -Raw | ConvertFrom-Json
    $token = $cred.claudeAiOauth.accessToken
    $hdr   = @{ 'Authorization' = "Bearer $token"; 'anthropic-beta' = 'oauth-2025-04-20' }
    Invoke-RestMethod -Uri 'https://api.anthropic.com/api/oauth/usage' -Headers $hdr -TimeoutSec 15
}

function Format-Reset($iso) {
    if (-not $iso) { return '?' }
    try { ([datetime]$iso).ToLocalTime().ToString('ddd HH:mm') } catch { '?' }
}

# ---------- window ----------
$form = New-Object System.Windows.Forms.Form
$form.FormBorderStyle = 'None'
$form.ShowInTaskbar   = $false
$form.TopMost         = $true
$form.StartPosition   = 'Manual'
$form.BackColor       = C $BackColor
$form.AutoSize        = $true
$form.AutoSizeMode    = 'GrowAndShrink'
$form.Padding         = New-Object System.Windows.Forms.Padding(6, 2, 6, 2)

$label = New-Object System.Windows.Forms.Label
$label.AutoSize  = $true
$label.Font      = New-Object System.Drawing.Font($FontName, $FontSize)
$label.ForeColor = C $TextColor
$label.Text      = '--' + $Separator + '--'
$form.Controls.Add($label)

$tip = New-Object System.Windows.Forms.ToolTip

function Place-Default {
    $scr = [System.Windows.Forms.Screen]::PrimaryScreen
    $tbH = $scr.Bounds.Bottom - $scr.WorkingArea.Bottom
    if ($tbH -le 0) { $tbH = 48 }
    $x = $scr.Bounds.Right - $OffsetRight - $form.Width
    $y = $scr.Bounds.Bottom - $tbH + [int](($tbH - $form.Height) / 2)
    $form.Location = New-Object System.Drawing.Point($x, $y)
}

function Place-Saved {
    if (Test-Path $posFile) {
        $p = (Get-Content $posFile) -split ','
        if ($p.Count -eq 2) { $form.Location = New-Object System.Drawing.Point([int]$p[0], [int]$p[1]); return }
    }
    Place-Default
}

$script:triedUpdate = $false
function Refresh-Usage {
    try {
        $u  = Get-Usage
        $s  = [math]::Round([double]$u.five_hour.utilization)
        $w  = [math]::Round([double]$u.seven_day.utilization)
        $pc = if ($ShowPercent) { '%' } else { '' }
        $label.Text = "$s$pc$Separator$w$pc"
        $max = [math]::Max($s, $w)
        $label.ForeColor = if ($max -ge $DangerAt) { C $DangerColor } elseif ($max -ge $WarnAt) { C $WarnColor } else { C $TextColor }
        $tip.SetToolTip($label, ("Session 5h: {0}%  (reset {1})`nWeekly 7d: {2}%  (reset {3})`nUpdated {4}" -f `
            $s, (Format-Reset $u.five_hour.resets_at), $w, (Format-Reset $u.seven_day.resets_at), (Get-Date -Format 'HH:mm')))
        $script:triedUpdate = $false
    } catch {
        $msg = $_.Exception.Message
        $label.Text = '!'
        $label.ForeColor = C $DangerColor
        if ($msg -match '401' -and -not $script:triedUpdate) {
            # Token expired: let Claude Code refresh its login, then retry once
            $script:triedUpdate = $true
            $tip.SetToolTip($label, 'Login expired - refreshing via Claude Code...')
            Start-Process -WindowStyle Hidden -FilePath 'claude' -ArgumentList 'update' -ErrorAction SilentlyContinue
            return
        }
        $tip.SetToolTip($label, "Error: $msg`nIf it persists, open PowerShell and run: claude auth login")
    }
}

# ---------- drag to move ----------
$script:drag = $false
$script:dragStart = $null
$label.Add_MouseDown({ param($s, $e)
    if ($e.Button -eq 'Left') { $script:drag = $true; $script:dragStart = $e.Location }
})
$label.Add_MouseMove({ param($s, $e)
    if ($script:drag) {
        $form.Left += $e.X - $script:dragStart.X
        $form.Top  += $e.Y - $script:dragStart.Y
    }
})
$label.Add_MouseUp({ param($s, $e)
    if ($script:drag) {
        $script:drag = $false
        "$($form.Left),$($form.Top)" | Set-Content $posFile
    }
})

# ---------- right-click menu ----------
$menu = New-Object System.Windows.Forms.ContextMenuStrip
[void]$menu.Items.Add('Refresh', $null, { Refresh-Usage })
[void]$menu.Items.Add('Reset position', $null, { Remove-Item $posFile -ErrorAction SilentlyContinue; Place-Default })
[void]$menu.Items.Add('Exit', $null, { $form.Close() })
$label.ContextMenuStrip = $menu
$form.ContextMenuStrip  = $menu

# ---------- timers ----------
$refreshTimer = New-Object System.Windows.Forms.Timer
$refreshTimer.Interval = $RefreshSec * 1000
$refreshTimer.Add_Tick({ Refresh-Usage })

# Keep the widget above the taskbar (the taskbar tries to cover it when clicked)
$topTimer = New-Object System.Windows.Forms.Timer
$topTimer.Interval = 1500
$topTimer.Add_Tick({
    [void][CTWin32]::SetWindowPos($form.Handle, [IntPtr](-1), 0, 0, 0, 0, 0x0013)  # NOSIZE|NOMOVE|NOACTIVATE
})

$form.Add_Shown({
    Refresh-Usage
    Place-Saved
    $refreshTimer.Start()
    $topTimer.Start()
})

[void]$form.ShowDialog()

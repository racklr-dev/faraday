#!/usr/bin/env bash
#
#  faraday-bolt.sh — lightning strike through a *gradient* FARADAY.
#                    Word is painted left-to-right from deep blue to cyan;
#                    the bolt flash overrides cells with pure white.
#
set -u

# ---------------------------------------------------------------- charset ---
UTF8=0
if command -v locale >/dev/null 2>&1 && locale charmap 2>/dev/null | grep -qi 'utf-\?8'; then
    UTF8=1
fi
if (( UTF8 )); then
    BLOCK='█'
    BOLT_CHARS=( '│' '╱' '╲' )
else
    BLOCK='#'
    BOLT_CHARS=( '|' '/' '\' )
fi

# ----------------------------------------------------------------- glyphs ---
declare -A GL
GL[F]='######|##    |##### |##    |##    '
GL[A]=' #### |##  ##|######|##  ##|##  ##'
GL[R]='##### |##  ##|##### |## ## |##  ##'
GL[D]='##### |##  ##|##  ##|##  ##|##### '
GL[Y]='##  ##|##  ##| #### |  ##  |  ##  '

WORD=FARADAY
H=5
TOP_PAD=6
BOT_PAD=1

declare -a ROW
for (( r = 0; r < H; r++ )); do ROW[r]=''; done
len=${#WORD}
for (( i = 0; i < len; i++ )); do
    ch=${WORD:i:1}
    IFS='|' read -r -a g <<< "${GL[$ch]}"
    for (( r = 0; r < H; r++ )); do
        ROW[r]+=${g[r]//#/$BLOCK}
        (( i < len - 1 )) && ROW[r]+=' '
    done
done
W=${#ROW[0]}
CH=$(( TOP_PAD + H + BOT_PAD ))

# ---------------------------------------------------------- screen metrics --
COLS=$(tput cols  2>/dev/null) || COLS=80
LINES=$(tput lines 2>/dev/null) || LINES=24
(( COLS  > 0 )) || COLS=80
(( LINES > 0 )) || LINES=24
if (( COLS < W + 2 || LINES < CH + 2 )); then
    echo "Terminal too small: need >= $((W+2)) cols x $((CH+2)) lines."
    exit 1
fi
LEFT=$(( (COLS - W) / 2 + 1 )); (( LEFT < 1 )) && LEFT=1
TOP=$(( (LINES - CH) / 2 ))   ; (( TOP  < 1 )) && TOP=1

# ------------------------------------------------------------------ ramps ---
# Hand-picked 256-colour palettes, painted left-to-right across the word.
# Reference: 17=#00005f  19=#0000af  21=#0000ff  32=#0087d7
#            39=#00afff  45=#00d7ff  51=#00ffff  87=#5fffff
#            123=#87ffff 159=#afffff 195=#d7ffff 231=#ffffff
declare -A RAMP
RAMP[dark]="16 16 17 17 18 18 19"       # barely there
RAMP[dim]="17 18 19 20 26 27 33"        # charging
RAMP[hot]="195 231 231 231 231 231 195" # strike flash (near-uniform white)
RAMP[bright]="33 39 45 51 87 123 159"   # cool cyan, brightens rightward
RAMP[warm]="25 32 39 45 51 87 123"      # softer cyan
RAMP[glow]="17 19 25 32 39 45 51"       # resting: deep blue → bright cyan
PHASE=dark

# --------------------------------------------------------------- bolt path --
declare -a BX BC BX_BR
make_bolt() {
    local y
    for (( y = 0; y < CH; y++ )); do BX[y]=-1; BC[y]=0; BX_BR[y]=-1; done
    local start=$(( W / 2 - 3 + RANDOM % 7 ))
    local end=$(( W / 2 - 3 + RANDOM % 7 ))
    local cur
    for (( y = 0; y < CH; y++ )); do
        local t=$(( y * 100 / (CH - 1) ))
        local base=$(( start + (end - start) * t / 100 ))
        cur=$(( base + RANDOM % 5 - 2 ))
        (( cur < 0 )) && cur=0
        (( cur >= W )) && cur=$(( W - 1 ))
        BX[y]=$cur
        if (( y == 0 )); then BC[y]=0
        else
            local dx=$(( cur - BX[y-1] ))
            if   (( dx == 0 )); then BC[y]=0
            elif (( dx > 0  )); then BC[y]=2
            else                     BC[y]=1
            fi
        fi
    done
    local nb=$(( 1 + RANDOM % 2 ))
    local k i
    for (( k = 0; k < nb; k++ )); do
        local by=$(( 1 + RANDOM % (CH - 4) ))
        local bdir=$(( RANDOM % 2 == 0 ? 1 : -1 ))
        local blen=$(( 2 + RANDOM % 2 ))
        for (( i = 1; i <= blen; i++ )); do
            local yy=$(( by + i ))
            local xx=$(( BX[by] + bdir * i ))
            if (( yy < CH && xx >= 0 && xx < W && BX_BR[yy] == -1 )); then
                BX_BR[yy]=$xx
            fi
        done
    done
}

# --------------------------------------------------------------- palette ----
RST=$'\033[0m'
HIDE=$'\033[?25l'
SHOW=$'\033[?25h'
HOT=$'\033[38;5;231m'
BOLT_C=$'\033[38;5;195m'
BOLT_HC=$'\033[38;5;231m'

# -------------------------------------------------------------- rendering ---
BOLT_VISIBLE=0
BOLT_UPTO=0
BOLT_ALL=0

render() {
    local r c line wr
    local -a ramp
    read -r -a ramp <<< "${RAMP[$PHASE]}"
    local nramp=${#ramp[@]}
    local denom=$(( W > 1 ? W - 1 : 1 ))

    for (( r = 0; r < CH; r++ )); do
        line=''
        wr=$(( r - TOP_PAD ))
        local is_word_row=0
        (( wr >= 0 && wr < H )) && is_word_row=1

        local show_bolt_here=0
        if (( BOLT_VISIBLE )); then
            if (( BOLT_ALL )); then show_bolt_here=1
            elif (( r <= BOLT_UPTO )); then show_bolt_here=1
            fi
        fi

        local cur_col=""
        for (( c = 0; c < W; c++ )); do
            local gi=$(( c * (nramp - 1) / denom ))
            local col=$'\033[38;5;'${ramp[gi]}'m'
            local cell=' '
            (( is_word_row )) && cell=${ROW[wr]:c:1}

            if (( show_bolt_here && c == BX[r] )); then
                if (( is_word_row )) && [[ $cell != ' ' ]]; then
                    col="$HOT"
                else
                    col="$BOLT_HC"
                    cell="${BOLT_CHARS[${BC[r]}]}"
                fi
            elif (( show_bolt_here && c == BX_BR[r] )); then
                if (( is_word_row )) && [[ $cell != ' ' ]]; then
                    col="$HOT"
                else
                    col="$BOLT_C"
                    cell="${BOLT_CHARS[${BC[r]}]}"
                fi
            fi

            if [[ "$col" != "$cur_col" ]]; then
                line+="$col"; cur_col="$col"
            fi
            line+="$cell"
        done
        printf '\033[%d;%dH%s%s' $(( TOP + r )) "$LEFT" "$line" "$RST"
    done
}

cleanup() { printf '\033[0m\033[?25h'; }
trap 'cleanup; exit 130' INT TERM

# ================================================================= animate ==
printf '\033[?25l\033[2J\033[H'

PHASE=dark; BOLT_VISIBLE=0; render; sleep 0.22

make_bolt
PHASE=dim; BOLT_VISIBLE=1; BOLT_ALL=0
BOLT_UPTO=0; render; sleep 0.018
BOLT_UPTO=2; render; sleep 0.018
BOLT_UPTO=4; render; sleep 0.018

PHASE=hot; BOLT_ALL=1; render; sleep 0.038
PHASE=bright;             render; sleep 0.050

BOLT_VISIBLE=0; PHASE=warm;   render; sleep 0.028
BOLT_VISIBLE=1; BOLT_ALL=1; PHASE=hot; render; sleep 0.024
BOLT_VISIBLE=0; PHASE=bright; render; sleep 0.024

PHASE=glow;   render; sleep 0.035
PHASE=bright; render; sleep 0.040
PHASE=warm;   render; sleep 0.060
PHASE=glow;   render; sleep 0.30

trap - INT TERM
printf '\033[%d;1H' $(( TOP + CH + 1 ))
cleanup
echo

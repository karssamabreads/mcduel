-- Public presentation only. No targets, costs, choices or changes to the duel.
-- The legacy SPSUMMONING message does not carry the summon type. Ask the core
-- at success, once for the entire group, including non-Pendulum monsters.
local function watch(event,op)
    local e=Effect.GlobalEffect()
    e:SetType(EFFECT_TYPE_FIELD+EFFECT_TYPE_CONTINUOUS)
    e:SetCode(event)
    e:SetOperation(op)
    Duel.RegisterEffect(e,0)
end
local last={}
local function scales()
    for tp=0,1 do
        for side=0,1 do
            local c=Duel.GetFieldCard(tp,LOCATION_PZONE,side)
            local key=tp*2+side
            local value=0
            if c and c:IsFaceup() then
                local s=side==0 and c:GetLeftScale() or c:GetRightScale()
                value=0x1000+c:GetSequence()*256+math.min(255,math.max(0,s))
            end
            if value~=(last[key] or 0) then
                last[key]=value
                Duel.Hint(HINT_NUMBER,tp,0x50440000+side*0x2000+value)
            end
        end
    end
end
watch(EVENT_ADJUST,scales)
watch(EVENT_SPSUMMON_SUCCESS,function(e,tp,eg)
    if not eg then return end
    local masks={[0]=0,[1]=0}
    for c in aux.Next(eg) do
        if c:IsSummonType(SUMMON_TYPE_PENDULUM) and c:IsFaceup() and c:IsLocation(LOCATION_MZONE) then
            local p=c:GetControler()
            masks[p]=masks[p] | (1 << c:GetSequence())
        end
    end
    for p=0,1 do
        if masks[p]~=0 then
            scales()
            Duel.Hint(HINT_NUMBER,p,0x50450000+masks[p])
        end
    end
end)

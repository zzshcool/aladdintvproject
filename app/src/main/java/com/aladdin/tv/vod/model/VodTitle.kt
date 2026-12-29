package com.aladdin.tv.vod.model

import java.text.Normalizer

/** Comparison only. Never replace display titles or URLs with the lookup key. */
internal object VodTitle {
    private val ambiguousSimplified = setOf(
        '后', '台', '里', '发', '干', '面', '只', '复', '游', '斗', '丑', '谷', '准', '范',
        '历', '钟', '松', '系', '征', '舍', '才', '么', '伙', '划', '冲', '卷', '别', '强',
        '托', '板', '背', '表', '制', '症', '脏', '采', '云', '克', '净', '并', '当', '恶',
        '了', '蒙', '冬', '出', '合', '回', '局', '纤', '余', '咸', '获', '须', '布', '家',
        '占', '夫', '周', '丰', '向', '适', '着', '几', '术', '胡', '注', '折', '秋', '抵',
        '念', '吊', '苏', '麻', '梁', '签', '沈', '沉', '致', '借', '启', '床', '欲', '叶',
    )
    private val toTrad = CharArray(65536) { it.toChar() }
    private val fold = CharArray(65536) { it.toChar() }.apply {
        // One-character mappings from Windows LCMapStringW (LCMAP_SIMPLIFIED_CHINESE).
        val from = "丟並亂亙亞伋伕佇佈佔佪併來侖侶侷俁係俠倀倆倉個們倖倣倫偉側偵偺偽傑傖傘備傢傭傯傳傴債傷傾僂僅僇僉僑僕僥僨僱價儀儂億儅儈儉儐儔儕儘償優儲儷儸儺儻儼兇兌兒兗內兩冊冑冪凈凍凜凱別刪剄則剋剎剛剝剮剴創剷劃劇劉劊劌劍劑劻勁動勗務勛勝勞勢勣勦勱勵勸勻匭匯匱區協卹卻厙厭厲厴參叢吋吳吶呂呎咼員唄唸問啞啟啣喚喪喫喬單喲嗆嗇嗎嗚嗩嗶嘆嘍嘔嘖嘗嘜嘩嘮嘯嘰嘵嘸噁噓噠噥噦噯噲噴噸噹嚀嚇嚌嚕嚙嚥嚦嚨嚮嚳嚴嚶囀囁囂囅囈囉囌囑囪圇國圍園圓圖團坰埡執堅堊堝堯報場堿塊塋塏塒塗塢塤塵塹墊墑墜墮墳墻墾壇壎壓壘壙壚壞壟壢壩壯壺壽夠夢夾奐奧奩奪奮妝妳姍姦姪娛婁婦婭媧媯媼媽嫗嫵嫻嬈嬋嬌嬙嬝嬡嬤嬪嬰嬸孃孌孫學孿宮寢實寧審寫寬寵寶將專尋對導尷屆屜屝屢層屨屬岡岧峴島峽崍崗崙崠崢崳嵐嵒嶁嶄嶇嶗嶠嶧嶸嶺嶼嶽巋巑巒巔巖巰巹帥師帳帶幀幃幗幘幟幣幫幬幹幾庂庫廁廂廄廈廚廝廟廠廡廢廣廩廬廱廳弒弔弳張強彆彈彊彌彎彙彥彫彿徑從徠復徬徹恆恥悅悵悶悽惡惱惲惻愛愜愨愴愷愾慄慇態慍慘慚慟慣慪慫慮慳慶慼憂憊憐憑憒憚憤憫憮憲憶懇應懌懍懞懟懣懨懲懶懷懸懺懼懾戀戇戉戔戧戩戰戲戶扐扠扢扺抃抆抎抴拋挶挾捍捨捫捲掃掄掙掛採揀揚換揮揹搆損搖搗搟搶摑摜摟摯摳摶摻撈撐撓撚撟撢撣撥撫撲撳撻撾撿擁擄擇擊擋擔據擠擣擬擯擰擱擲擴擷擺擻擼擾攄攆攏攔攖攙攛攜攝攢攣攤攪攬攷敗敘敵數斂斃斕斬斷旂時晉晝晞暈暉暘暢暫暱暸曄曆曇曉曖曠曬書會朧朮杇東枙枴柵桿梔條梟棄棖棗棟棧棲椏楊楓楨業極榦榪榮榿槃構槍槓槧槨槳樁樂樅樑樓標樞樣樸樹樺橈橋機橢橫檁檉檔檜檢檣檯檳檸檻櫃櫓櫚櫛櫝櫞櫟櫥櫧櫨櫪櫬櫳櫸櫺櫻欄權欏欒欖欞欽歎歐歟歡歲歷歸歿殘殞殤殫殮殯殲殺殼毀毆毌毬毿氈氌氣氫氬氳氾汍汎汙決沒沖況洩洶浬浹涇涼淒淚淥淨淪淵淶淺渙減渦測渾湊湞湧湯溈準溝溫溼滄滅滌滎滬滯滲滷滸滾滿漁漚漢漣漬漲漸漿潁潑潔潛潟潤潯潰潷潿澀澆澇澗澠澤澩澮澱濁濃濕濘濛濟濤濫濰濱濺濼濾瀅瀆瀉瀋瀏瀕瀘瀝瀟瀠瀧瀨瀰瀲瀾灃灄灑灕灘灝灣灤災為烏烴無煉煒煙煢煥煩煬熒熗熱熾燁燄燈燉燐燒燙燜營燦燬燭燴燼燾爍爐爛爭爺爾牆牘牪牴牽犖犛犢犧狀狹狽猙猶猻獄獅獎獨獪獫獮獰獲獵獷獸獺獻獼玀玆玨珮現琺琿瑋瑣瑤瑩瑪瑯璉璣璦環璽瓊瓏瓔瓖瓚甌甕產甦畝畢畫畬異當疇疊疿痙痠痲痳痺瘋瘍瘓瘞瘡瘧瘺療癆癇癉癘癟癡癢癤癥癩癬癭癮癰癱癲發皚皰皸皺皻盜盞盡監盤盧盪眥眾睏睜睞睪瞇瞞瞭瞼矇矓矚矯砲硃硤硨硯碩碭確碼磚磣磧磯磽礎礙礦礪礫礬礱祅祇祐祕祿禍禎禦禪禮禰禱禿秈稅稈稜稟種稱穀穌積穎穡穢穩穫窩窪窮窯窶窺竄竅竇竊競笻筆筍筧箄箇箋箏節範築篋篠篤篩篳簀簍簑簞簡簣簫簷簽簾籃籌籐籜籟籠籤籥籩籪籬籮籲粵糝糞糢糧糰糲糴糶糾紀紂約紅紆紇紈紉紋納紐紓純紕紗紙級紛紜紡細紱紲紳紹紺紼紿絀終絃組絆絎結絕絛絞絡絢給絨統絲絳絹綁綃綆綈綏經綜綞綠綢綣綬維綰綱網綴綵綸綹綺綻綽綾綿緄緇緊緋緒緗緘緙線緝緞締緡緣緦編緩緬緯緱緲練緶緹緻縈縉縊縋縐縑縚縛縝縞縟縣縫縭縮縯縱縲縳縴縵縶縷縹總績繃繅繆繈繒織繕繚繞繡繢繩繪繫繭繯繰繳繹繼繽繾纈纊續纍纏纓纔纖纘纜缽罈罌罰罵罷羅羆羈羋羥羨義習翹耑耬聖聞聯聰聲聳聵聶職聹聽聾肅脅脈脛脣脧脩脫脹腎腡腦腫腳腸膃膚膠膩膽膾膿臉臍臏臘臚臟臠臥臨臺與興舉舊艙艣艤艦艫艱艷艸芐芻苧茍茲荊莊莖莢莧華菴萇萊萬萵葉葒著葦葯葷蒔蒞蒼蓀蓋蓮蓯蓽蔆蔔蔞蔣蔥蔦蔭蕁蕆蕎蕓蕕蕘蕢蕩蕪蕭蕷薈薊薌薑薔薟薦薧薩薺藍藎藝藥藪藶藷藹藺蘄蘆蘇蘊蘋蘗蘚蘞蘢蘭蘺蘿處虛虜號虧蛺蛻蜆蝕蝦蝸螄螞螢螻蟄蟈蟣蟬蟯蟲蟶蟻蠅蠆蠐蠑蠔蠟蠣蠱蠶蠻衊術衛衝衹袞裊裏補裝裡製複褲褳褸褻襖襝襠襤襪襬襯襲覈見規覓視覘覡覦親覬覯覲覷覺覽覿觀觔觴觶觸訂訃計訊訌討訐訓訕訖託記訛訝訟訢訣訥訪設許訴訶診註証詁詆詎詐詒詔評詘詛詞詠詡詢詣試詩詫詬詭詮詰話該詳詵詼詿誄誅誆誇誌認誑誒誕誘誚語誠誡誣誤誥誦誨說誰課誶誹誼調諂諄談諉請諍諏諑諒論諗諛諜諞諢諤諦諧諫諭諮諱諳諶諷諸諺諼諾謀謁謂謄謅謊謎謐謔謖謗謙謚講謝謠謨謫謬謳謹謾證譎譏譖識譙譚譜譟譫譯議譴護譽讀變讎讒讓讕讖讚讜讞豈豎豐豔豬貍貓貝貞負財貢貧貨販貪貫責貯貰貲貳貴貶買貸貺費貼貽貿賀賁賂賃賄賅資賈賊賑賒賓賕賚賜賞賠賡賢賣賤賦賧質賬賭賴賺賻購賽賾贄贅贈贊贍贏贐贓贖贗贛趕趙趨趲跡跼踐踡踫踴蹌蹕蹠蹣蹤蹺躉躊躋躍躑躒躓躕躚躡躥躦躪軀車軋軌軍軒軔軛軟軫軸軹軺軻軼軾較輅輇載輊輒輓輔輕輛輜輝輞輟輥輦輩輪輯輳輸輻輾輿轂轄轅轆轉轍轎轔轟轡轢轤辦辭辮辯農迆迴迺逕這連週進遊運過達違遙遜遞遠適遲遷選遺遼邁還邇邊邏邐郃郟郵鄆鄉鄒鄔鄖鄧鄭鄰鄲鄴鄶鄺酈醃醜醞醫醬釀釁釃釅釋釐釓釔釕釗釘釙針釣釤釦釧釩釬釵釷釹鈀鈁鈄鈉鈍鈐鈑鈔鈕鈞鈣鈥鈦鈧鈮鈰鈳鈴鈷鈸鈹鈺鈽鈾鈿鉀鉅鉆鉈鉉鉋鉍鉑鉗鉚鉛鉞鉤鉦鉬鉭鉸鉺鉻鉿銀銃銅銑銓銖銘銚銜銠銣銥銦銨銩銪銫銬銲銳銷銹銻銼鋁鋃鋅鋇鋌鋏鋒鋝鋟鋤鋦鋨鋪鋮鋯鋰鋱鋸鋼錁錄錆錈錐錒錕錘錙錚錛錟錠錢錦錨錫錮錯錳錶錸鍆鍇鍊鍋鍍鍔鍘鍛鍤鍥鍬鍰鍵鍶鍺鍾鎂鎊鎔鎖鎗鎘鎢鎣鎦鎧鎩鎪鎬鎮鎰鎳鎵鏃鏇鏈鏌鏍鏑鏗鏘鏜鏝鏞鏟鏡鏢鏤鏨鏵鏷鏹鏽鐃鐉鐋鐐鐒鐓鐔鐘鐙鐠鐨鐫鐮鐲鐳鐵鐸鐺鐽鐿鑄鑊鑌鑑鑒鑠鑣鑤鑭鑰鑲鑷鑼鑽鑾鑿長門閂閃閆閉開閌閎閏閑閒間閔閘閡閣閤閥閨閩閫閬閭閱閶閹閻閼閽閾閿闃闆闈闊闋闌闐闔闕闖關闞闡闢闥阨阯陘陜陝陣陰陳陸陽隄隉隊階隕際隨險隱隴隸隻雋雖雙雛雜雞離難雲電霑霤霧霽靂靄靈靚靜靦靨鞏鞦韁韃韆韉韋韌韓韙韜韞韻響頁頂頃項順頇須頊頌頎頏預頑頒頓頗領頜頡頤頦頭頰頷頸頹頻顆題額顎顏顓願顙顛類顢顥顧顫顯顰顱顳顴風颮颯颱颳颶颺颼飄飆飛飢飩飪飫飭飯飲飴飼飽飾餃餅餉養餌餑餒餓餘餚餛餞餡館餳餵餼餽餾餿饃饅饈饉饋饌饑饒饗饜饞馬馭馮馱馳馴駁駐駑駒駔駕駘駙駛駝駟駢駭駱駿騁騅騍騎騏騖騙騫騭騮騰騶騷騸騾驀驁驂驃驄驅驊驍驏驕驗驚驛驟驢驤驥驪骯髏髒體髕髖髮鬆鬍鬚鬢鬥鬧鬨鬩鬮鬱魎魘魚魯魴魷鮐鮑鮒鮚鮞鮪鮫鮭鮮鯀鯁鯇鯉鯊鯔鯖鯛鯡鯢鯤鯧鯨鯪鯫鯰鯽鰈鰉鰍鰒鰓鰣鰥鰨鰩鰭鰱鰲鰳鰷鰹鰻鰾鱈鱉鱒鱔鱖鱗鱘鱟鱧鱭鱷鱸鱺鳥鳧鳩鳳鳴鳶鴆鴇鴉鴕鴛鴝鴟鴣鴦鴨鴯鴰鴻鴿鵂鵑鵒鵓鵜鵝鵠鵡鵪鵬鵯鵲鶇鶉鶘鶚鶩鶯鶱鶴鶻鶼鶿鷂鷓鷗鷙鷚鷥鷦鷯鷲鷳鷴鷸鷹鷺鸕鸚鸛鸝鸞鹵鹹鹺鹼鹽麗麥麩麵麼黃黌點黨黲黴黷黽黿鼇鼉鼕鼴齊齋齏齒齔齙齜齟齠齡齣齦齧齪齬齲齷龍龐龔龕龜"
        val to = "丢并乱亘亚汲夫伫布占徊并来仑侣局俣系侠伥俩仓个们幸仿伦伟侧侦咱伪杰伧伞备家佣偬传伛债伤倾偻仅戮佥侨仆侥偾雇价仪侬亿当侩俭傧俦侪尽偿优储俪罗傩傥俨凶兑儿兖内两册胄幂净冻凛凯别删刭则克刹刚剥剐剀创铲划剧刘刽刿剑剂匡劲动勖务勋胜劳势积剿劢励劝匀匦汇匮区协恤却厍厌厉厣参丛寸吴呐吕尺呙员呗念问哑启衔唤丧吃乔单哟呛啬吗呜唢哔叹喽呕啧尝唛哗唠啸叽哓呒恶嘘哒哝哕嗳哙喷吨当咛吓哜噜啮咽呖咙向喾严嘤啭嗫嚣冁呓罗苏嘱囱囵国围园圆图团垧垭执坚垩埚尧报场碱块茔垲埘涂坞埙尘堑垫墒坠堕坟墙垦坛埙压垒圹垆坏垄坜坝壮壶寿够梦夹奂奥奁夺奋妆你姗奸侄娱娄妇娅娲妫媪妈妪妩娴娆婵娇嫱袅嫒嬷嫔婴婶娘娈孙学孪宫寝实宁审写宽宠宝将专寻对导尴届屉扉屡层屦属冈迢岘岛峡崃岗仑岽峥嵛岚岩嵝崭岖崂峤峄嵘岭屿岳岿漓峦巅岩巯卺帅师帐带帧帏帼帻帜币帮帱干几仄库厕厢厩厦厨厮庙厂庑废广廪庐痈厅弑吊弪张强别弹强弥弯汇彦雕佛径从徕复旁彻恒耻悦怅闷凄恶恼恽恻爱惬悫怆恺忾栗殷态愠惨惭恸惯怄怂虑悭庆戚忧惫怜凭愦惮愤悯怃宪忆恳应怿檩蒙怼懑恹惩懒怀悬忏惧慑恋戆钺戋戗戬战戏户仂叉扦抵拚擦殒曳抛局挟扞舍扪卷扫抡挣挂采拣扬换挥背构损摇捣擀抢掴掼搂挚抠抟掺捞撑挠捻挢掸掸拨抚扑揿挞挝捡拥掳择击挡担据挤捣拟摈拧搁掷扩撷摆擞撸扰摅撵拢拦撄搀撺携摄攒挛摊搅揽考败叙敌数敛毙斓斩断旗时晋昼曦晕晖阳畅暂昵了晔历昙晓暧旷晒书会胧术圬东栀拐栅杆栀条枭弃枨枣栋栈栖桠杨枫桢业极干杩荣桤盘构枪杠椠椁桨桩乐枞梁楼标枢样朴树桦桡桥机椭横檩柽档桧检樯台槟柠槛柜橹榈栉椟橼栎橱槠栌枥榇栊榉棂樱栏权椤栾榄棂钦叹欧欤欢岁历归殁残殒殇殚殓殡歼杀壳毁殴毋球毵毡氇气氢氩氲泛丸泛污决没冲况泄汹里浃泾凉凄泪渌净沦渊涞浅涣减涡测浑凑浈涌汤沩准沟温湿沧灭涤荥沪滞渗卤浒滚满渔沤汉涟渍涨渐浆颍泼洁潜泻润浔溃滗涠涩浇涝涧渑泽泶浍淀浊浓湿泞蒙济涛滥潍滨溅泺滤滢渎泻渖浏濒泸沥潇潆泷濑弥潋澜沣滠洒漓滩灏湾滦灾为乌烃无炼炜烟茕焕烦炀荧炝热炽烨焰灯炖磷烧烫焖营灿毁烛烩烬焘烁炉烂争爷尔墙牍瘪抵牵荦犁犊牺状狭狈狰犹狲狱狮奖独狯猃猕狞获猎犷兽獭献猕猡兹珏佩现珐珲玮琐瑶莹玛琅琏玑瑷环玺琼珑璎镶瓒瓯瓮产苏亩毕画畲异当畴叠痱痉酸麻麻痹疯疡痪瘗疮疟瘘疗痨痫瘅疠瘪痴痒疖症癞癣瘿瘾痈瘫癫发皑疱皲皱隳盗盏尽监盘卢荡眦众困睁睐睾眯瞒了睑蒙胧瞩矫炮朱硖砗砚硕砀确码砖碜碛矶硗础碍矿砺砾矾砻祆只佑秘禄祸祯御禅礼祢祷秃籼税秆棱禀种称谷稣积颖穑秽稳获窝洼穷窑窭窥窜窍窦窃竞筇笔笋笕箅个笺筝节范筑箧筱笃筛筚箦篓蓑箪简篑箫檐签帘篮筹藤箨籁笼签龠笾簖篱箩吁粤糁粪馍粮团粝籴粜纠纪纣约红纡纥纨纫纹纳纽纾纯纰纱纸级纷纭纺细绂绁绅绍绀绋绐绌终弦组绊绗结绝绦绞络绚给绒统丝绦绢绑绡绠绨绥经综缍绿绸绻绶维绾纲网缀彩纶绺绮绽绰绫绵绲缁紧绯绪缃缄缂线缉缎缔缗缘缌编缓缅纬缑缈练缏缇致萦缙缢缒绉缣绦缚缜缟缛县缝缡缩演纵缧缚纤缦絷缕缥总绩绷缫缪襁缯织缮缭绕绣缋绳绘系茧缳缲缴绎继缤缱缬纩续累缠缨才纤缵缆钵坛罂罚骂罢罗罴羁芈羟羡义习翘端耧圣闻联聪声耸聩聂职聍听聋肃胁脉胫唇睃修脱胀肾脶脑肿脚肠腽肤胶腻胆脍脓脸脐膑腊胪脏脔卧临台与兴举旧舱橹舣舰舻艰艳艹苄刍苎苟兹荆庄茎荚苋华庵苌莱万莴叶荭着苇药荤莳莅苍荪盖莲苁荜菱卜蒌蒋葱茑荫荨蒇荞芸莸荛蒉荡芜萧蓣荟蓟芗姜蔷莶荐槁萨荠蓝荩艺药薮苈薯蔼蔺蕲芦苏蕴苹蘖藓蔹茏兰蓠萝处虚虏号亏蛱蜕蚬蚀虾蜗蛳蚂萤蝼蛰蝈虮蝉蛲虫蛏蚁蝇虿蛴蝾蚝蜡蛎蛊蚕蛮蔑术卫冲只衮袅里补装里制复裤裢褛亵袄裣裆褴袜摆衬袭核见规觅视觇觋觎亲觊觏觐觑觉览觌观筋觞觯触订讣计讯讧讨讦训讪讫托记讹讶讼欣诀讷访设许诉诃诊注证诂诋讵诈诒诏评诎诅词咏诩询诣试诗诧诟诡诠诘话该详诜诙诖诔诛诓夸志认诳诶诞诱诮语诚诫诬误诰诵诲说谁课谇诽谊调谄谆谈诿请诤诹诼谅论谂谀谍谝诨谔谛谐谏谕谘讳谙谌讽诸谚谖诺谋谒谓誊诌谎谜谧谑谡谤谦谥讲谢谣谟谪谬讴谨谩证谲讥谮识谯谭谱噪谵译议谴护誉读变雠谗让谰谶赞谠谳岂竖丰艳猪狸猫贝贞负财贡贫货贩贪贯责贮贳赀贰贵贬买贷贶费贴贻贸贺贲赂赁贿赅资贾贼赈赊宾赇赉赐赏赔赓贤卖贱赋赕质账赌赖赚赙购赛赜贽赘赠赞赡赢赆赃赎赝赣赶赵趋趱迹局践蜷碰踊跄跸跖蹒踪跷趸踌跻跃踯跞踬蹰跹蹑蹿躜躏躯车轧轨军轩轫轭软轸轴轵轺轲轶轼较辂辁载轾辄挽辅轻辆辎辉辋辍辊辇辈轮辑辏输辐辗舆毂辖辕辘转辙轿辚轰辔轹轳办辞辫辩农迤回乃迳这连周进游运过达违遥逊递远适迟迁选遗辽迈还迩边逻逦合郏邮郓乡邹邬郧邓郑邻郸邺郐邝郦腌丑酝医酱酿衅酾酽释厘钆钇钌钊钉钋针钓钐扣钏钒钎钗钍钕钯钫钭钠钝钤钣钞钮钧钙钬钛钪铌铈钶铃钴钹铍钰钸铀钿钾钜钻铊铉刨铋铂钳铆铅钺钩钲钼钽铰铒铬铪银铳铜铣铨铢铭铫衔铑铷铱铟铵铥铕铯铐焊锐销锈锑锉铝锒锌钡铤铗锋锊锓锄锔锇铺铖锆锂铽锯钢锞录锖锩锥锕锟锤锱铮锛锬锭钱锦锚锡锢错锰表铼钔锴链锅镀锷铡锻锸锲锹锾键锶锗锺镁镑熔锁枪镉钨蓥镏铠铩锼镐镇镒镍镓镞镟链镆镙镝铿锵镗镘镛铲镜镖镂錾铧镤镪锈铙铣铴镣铹镦镡钟镫镨镄镌镰镯镭铁铎铛钽镱铸镬镔监鉴铄镳刨镧钥镶镊锣钻銮凿长门闩闪闫闭开闶闳闰闲闲间闵闸阂阁合阀闺闽阃阆闾阅阊阉阎阏阍阈阌阒板闱阔阕阑阗阖阙闯关阚阐辟闼厄址陉陕陕阵阴陈陆阳堤陧队阶陨际随险隐陇隶只隽虽双雏杂鸡离难云电沾溜雾霁雳霭灵靓静腼靥巩秋缰鞑千鞯韦韧韩韪韬韫韵响页顶顷项顺顸须顼颂颀颃预顽颁顿颇领颌颉颐颏头颊颔颈颓频颗题额颚颜颛愿颡颠类颟颢顾颤显颦颅颞颧风飑飒台刮飓扬飕飘飙飞饥饨饪饫饬饭饮饴饲饱饰饺饼饷养饵饽馁饿余肴馄饯馅馆饧喂饩馈馏馊馍馒馐馑馈馔饥饶飨餍馋马驭冯驮驰驯驳驻驽驹驵驾骀驸驶驼驷骈骇骆骏骋骓骒骑骐骛骗骞骘骝腾驺骚骟骡蓦骜骖骠骢驱骅骁骣骄验惊驿骤驴骧骥骊肮髅脏体髌髋发松胡须鬓斗闹哄阋阄郁魉魇鱼鲁鲂鱿鲐鲍鲋鲒鲕鲔鲛鲑鲜鲧鲠鲩鲤鲨鲻鲭鲷鲱鲵鲲鲳鲸鲮鲰鲶鲫鲽鳇鳅鳆鳃鲥鳏鳎鳐鳍鲢鳌鳓鲦鲣鳗鳔鳕鳖鳟鳝鳜鳞鲟鲎鳢鲚鳄鲈鲡鸟凫鸠凤鸣鸢鸩鸨鸦鸵鸳鸲鸱鸪鸯鸭鸸鸹鸿鸽鸺鹃鹆鹁鹈鹅鹄鹉鹌鹏鹎鹊鸫鹑鹕鹗鹜莺骞鹤鹘鹣鹚鹞鹧鸥鸷鹨鸶鹪鹩鹫鹇鹇鹬鹰鹭鸬鹦鹳鹂鸾卤咸鹾硷盐丽麦麸面麽黄黉点党黪霉黩黾鼋鳌鼍冬鼹齐斋齑齿龀龅龇龃龆龄出龈啮龊龉龋龌龙庞龚龛龟"
        val revCandidates = HashMap<Char, MutableSet<Char>>()
        from.indices.forEach {
            val t = from[it]
            val s = to[it]
            this[t.code] = s
            if (s != t) revCandidates.getOrPut(s) { HashSet() }.add(t)
        }
        this['牀'.code] = '床'
        this['慾'.code] = '欲'
        this['爲'.code] = '为'
        this['臺'.code] = '台'
        this['後'.code] = '后'
        this['乾'.code] = '干'
        this['夥'.code] = '伙'
        for ((s, trads) in revCandidates) {
            if (trads.size == 1 && s !in ambiguousSimplified) {
                toTrad[s.code] = trads.first()
            }
        }
        toTrad['为'.code] = '為'
    }
    private val yearTag = Regex("""[(【\[]\s*((?:19|20)\d{2})\s*[)】\]]""")
    private val edition = Regex("""(?:国语|粤语|普通话|原声|配音|双语|繁中|简中|中字|中文字幕|tc中字|hd中字|bd中字|uhd中字|4k中字|1080p中字|720p中字|蓝光中字|高清中字|完整版|未删减版|无删减版|抢先版|修复版|导演剪辑版|加长版|重制版|重置版|特别剪辑版|电影解说|高清|1080p|4k|hd)(?:版)?""")
    private val brackets = Regex("""[(【\[]([^()【】\[\]]+)[)】\]]""")
    private val suffix = Regex("""(?:[\s\p{Pd}·]+(?:台剧|韩剧|日剧|陆剧|港剧|美剧|泰剧|中国台湾|中国大陆|中国香港|台湾|韩国|日本|美国|泰国)|国语版?|粤语版?|普通话版?|原声版|完整版|未删减版|无删减版|抢先版|修复版|导演剪辑版|加长版|重制版|重置版|特别剪辑版|电影解说|tc中字|hd中字|bd中字|uhd中字|4k中字|1080p中字|720p中字|蓝光中字|高清中字|线上看|更新至第?\d+[集期]|全\d+集)$""")
    private val season = Regex("""第([零〇一二三四五六七八九十两\d]+)(季|部)|(?<![a-z])(?:season|s)(\d{1,2})(?!\d)""")
    private val seasonSpace = Regex("""(第|season|(?<![a-z])s)\s+(?=[零一二三四五六七八九十\d])|(?<=[零一二三四五六七八九十\d])\s+(?=[季部])""")
    private val spaces = Regex("""[\s\p{Z}\u200B\uFEFF]+""")
    // 包含 Unicode 全部破折號／連字號（如 U+2011 ‑、U+2013 –、U+2014 —）
    private val punctuation = Regex("""[\s\p{Pd}_:：·•.,，。!！?？'"「」『』《》/／\\]""")
    private val keywordTokenSplit = Regex("""[\s\p{Z}\p{Pd}_:：·•.,，。!！?？'"「」『』《》/／\\]+""")
    private val yearSuffix = Regex("""((?:19|20)\d{2})年""")

    private fun numeral(value: String): Int? {
        value.toIntOrNull()?.let { return it }
        val digits = "零一二三四五六七八九"
        val text = value.replace('两', '二').replace('〇', '零')
        if (text.length == 1 && text != "十") return digits.indexOf(text[0]).takeIf { it >= 0 }
        if (!text.matches(Regex("[一二三四五六七八九]?十[一二三四五六七八九]?"))) return null
        return (if (text.startsWith("十")) 1 else digits.indexOf(text.first())) * 10 +
            (if (text.endsWith("十")) 0 else digits.indexOf(text.last()))
    }

    private val trailingYear = Regex("""(?<=[\u3400-\u9FFF])(20[12]\d)$""")
    private val webFormatting = Regex("""[\p{Cf}\uFE00-\uFE0F]""")
    private val dramaTags = mapOf(
        "台剧" to "台灣", "韩剧" to "韓國", "日剧" to "日本",
        "陆剧" to "大陸", "港剧" to "香港", "美剧" to "美國", "泰剧" to "泰國",
    )
    private val regionBracketTags = mapOf(
        "中国台湾" to "台灣", "台湾" to "台灣",
        "中国大陆" to "大陸", "大陆" to "大陸",
        "中国香港" to "香港", "香港" to "香港",
        "韩国" to "韓國", "日本" to "日本", "美国" to "美國", "泰国" to "泰國",
    )
    private val leadingMediaTags = setOf("电影", "综艺", "动漫", "动画", "纪录片", "短剧", "电视剧")
    private val protectedBracketMarkers = Regex("""第[零〇一二三四五六七八九十两\d]+[季部]|(?:season|s)\s*\d+|电影|剧场版|特别篇|番外|外传|前传|续集""")
    private val xiShuoPrefix = Regex("""^(?:【戏说台湾】|\[戏说台湾\]|\(戏说台湾\)|戏说台湾\s*[:：\p{Pd}·之]?\s*)""")
    private val xiShuoDisplayPrefix = Regex("""^(?:【[戲戏][說说][臺台][灣湾]】|\[[戲戏][說说][臺台][灣湾]\]|\([戲戏][說说][臺台][灣湾]\)|[戲戏][說说][臺台][灣湾]\s*[:：\p{Pd}·之]?\s*)""")
    data class Identity(val key: String, val year: String, val version: String, val region: String)

    fun hasTraditionalChars(text: String): Boolean =
        text.any { ch -> fold[ch.code] != ch }

    private fun mapChars(text: String, table: CharArray): String {
        if (text.isEmpty()) return text
        var changed = false
        for (ch in text) {
            if (table[ch.code] != ch) {
                changed = true
                break
            }
        }
        if (!changed) return text
        return buildString(text.length) {
            for (ch in text) append(table[ch.code])
        }
    }

    /** 供簡體片源／MacCMS API 搜尋使用：將繁體關鍵字轉為簡體以提升命中率。 */
    fun toSimplifiedSearch(text: String): String = mapChars(text, fold)

    /** 僅供 UI 顯示層使用：以保守的一對一映射轉為繁體，避免改壞原始 title/URL 或歧義字。 */
    fun toTraditionalDisplay(text: String): String = mapChars(text, toTrad)

    fun seriesCollectionTitle(title: String): String? {
        val raw = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase().replace(webFormatting, "")
        val simplified = buildString { raw.forEach { append(fold[it.code]) } }.trim()
        if (xiShuoPrefix.containsMatchIn(simplified)) {
            val sub = xiShuoPrefix.replaceFirst(simplified, "").trim()
            if (sub.isNotEmpty()) return "戲說台灣"
        }
        return null
    }

    fun seriesUnitLabel(title: String): String {
        val raw = Normalizer.normalize(title, Normalizer.Form.NFKC).replace(webFormatting, "").trim()
        return xiShuoDisplayPrefix.replaceFirst(raw, "").trim().ifEmpty { raw }
    }

    fun sourceLabel(item: VodItem): String {
        val version = identify(item).version
        val label = when (version) {
            "国语", "国语版" -> "國語"
            "粤语", "粤语版" -> "粵語"
            "原声", "原声版" -> "原聲"
            "普通话", "普通话版" -> "普通話"
            "双语", "双语版" -> "雙語"
            else -> version
        }
        return listOf(item.site.displayName, label, item.remark).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun normalizeTitleCore(rawTitle: String): Identity {
        val raw = Normalizer.normalize(rawTitle, Normalizer.Form.NFKC).lowercase()
            .replace(webFormatting, "")
        val simplified = mapChars(raw, fold)
        val year = yearTag.find(simplified)?.groupValues?.get(1).orEmpty()
        var region = ""
        var version = ""
        var name = brackets.replace(simplified) { match ->
            val tag = match.groupValues[1].trim()
            when {
                yearTag.matches(match.value) -> ""
                tag in dramaTags -> { region = dramaTags.getValue(tag); "" }
                tag in regionBracketTags && simplified.length > match.value.length -> {
                    if (region.isEmpty()) region = regionBracketTags.getValue(tag)
                    ""
                }
                tag in leadingMediaTags && match.range.first == 0 && simplified.length > match.value.length -> ""
                (tag == "剧" || tag == "剧版") && match.range.first > 0 -> ""
                edition.matches(tag) -> { version = tag; "" }
                else -> tag
            }
        }.trim()
        while (true) {
            val tail = suffix.find(name) ?: break
            if (tail.range.first == 0) break
            val tailTrimmed = tail.value.trim().trimStart('-', '‑', '–', '—', '·')
            if (tailTrimmed in dramaTags && region.isEmpty()) region = dramaTags.getValue(tailTrimmed)
            if (tailTrimmed in regionBracketTags && region.isEmpty()) region = regionBracketTags.getValue(tailTrimmed)
            if (edition.matches(tailTrimmed)) version = tailTrimmed
            name = name.take(tail.range.first).trim()
        }
        val normalized = season.replace(name.replace(seasonSpace, "$1")) {
            val n = numeral(it.groupValues[1].ifBlank { it.groupValues[3] }) ?: return@replace it.value
            if (it.groupValues[2] == "部") "第" + n + "部" else "第" + n + "季"
        }.replace(yearSuffix, "$1")
        val key = normalized.replace(spaces, "").replace(punctuation, "")
        return Identity(key, year, version, region)
    }

    fun identify(item: VodItem): Identity {
        val core = normalizeTitleCore(item.title)
        var key = core.key
        var year = core.year
        val tail = trailingYear.find(key)
        if (tail != null && year.isEmpty() && (item.year.isBlank() || item.year == tail.value)) {
            year = tail.value
            key = key.take(tail.range.first)
        }
        // Exact source alias only. Prefix matching would also collapse unrelated sequels.
        if (item.site == VodSite.AIGM_TV && key == "女帝之路") key = "女帝"
        return Identity(key, year, core.version, core.region)
    }

    /** 將別名／原名轉為可比較的正規化 key；過短或純數字／泛用標籤回傳空字串。 */
    fun aliasKey(alias: String): String {
        val key = normalizeTitleCore(alias).key
        if (key.length < 2 || key.all { it.isDigit() }) return ""
        return key
    }

    /** 若片名含非版次類括號副標題（如「2026 SBS 歌謠大戰 (30週年歌謠大戰)」），產出去括號主標題鍵供跨站別名比對。 */
    fun strippedSubtitleKey(rawTitle: String): String {
        val raw = Normalizer.normalize(rawTitle, Normalizer.Form.NFKC).lowercase().replace(webFormatting, "")
        val simplified = mapChars(raw, fold)
        var removed = false
        val stripped = brackets.replace(simplified) { match ->
            val tag = match.groupValues[1].trim()
            if (protectedBracketMarkers.containsMatchIn(tag)) {
                match.value
            } else {
                removed = true
                " "
            }
        }.trim()
        if (!removed) return ""
        val strippedKey = normalizeTitleCore(stripped).key
        val fullKey = normalizeTitleCore(rawTitle).key
        if (strippedKey.length < 3 || strippedKey == fullKey || strippedKey.all { it.isDigit() }) return ""
        return strippedKey
    }

    private fun compactSearchKey(text: String): String {
        val raw = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().replace(webFormatting, "")
        return mapChars(raw, fold).replace(spaces, "").replace(punctuation, "")
    }

    /** 過濾忽略 wd 參數或單字誤中的搜尋雜訊，依片名與別名驗證與關鍵字之相關度。 */
    fun matchesSearchKeyword(item: VodItem, keyword: String): Boolean {
        val kwKey = compactSearchKey(keyword)
        if (kwKey.length < 2) return true
        val candidates = buildList(1 + item.aliases.size) {
            add(compactSearchKey(item.title))
            for (alias in item.aliases) {
                val ak = compactSearchKey(alias)
                if (ak.isNotEmpty()) add(ak)
            }
        }
        if (candidates.any { it.contains(kwKey) }) return true
        val rawTokens = Normalizer.normalize(keyword, Normalizer.Form.NFKC).lowercase()
            .replace(webFormatting, "")
            .split(keywordTokenSplit)
            .map { mapChars(it, fold) }
            .filter { it.isNotEmpty() }
        if (rawTokens.size >= 2) {
            val matchedTokens = rawTokens.filter { tok -> candidates.any { it.contains(tok) } }
            val matchedAll = matchedTokens.size == rawTokens.size
            val matchedMeaningfulChars = matchedTokens.filter { it.length >= 2 }.sumOf { it.length }
            // 避免「嗨！營業中」被拆成「嗨」+「營業中」時，僅中單字「嗨」就誤放行「嗨！道奇」
            if (matchedAll || (matchedTokens.size * 2 >= rawTokens.size && matchedMeaningfulChars >= 2)) {
                return true
            }
        }
        if (kwKey.length == 2) return false
        val minShared = maxOf(2, (kwKey.length * 2 + 4) / 5)
        return candidates.any { cand ->
            if (cand.length < 2) return@any false
            var shared = 0
            for (i in kwKey.indices) {
                val ch = kwKey[i]
                if (kwKey.indexOf(ch) == i && cand.indexOf(ch) >= 0) shared++
            }
            if (shared < minShared) return@any false
            (0 until kwKey.length - 1).any { i -> cand.contains(kwKey.substring(i, i + 2)) }
        }
    }
}

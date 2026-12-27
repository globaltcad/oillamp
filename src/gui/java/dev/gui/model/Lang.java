package dev.gui.model;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;

/// The words of Genies: every text the window shows, in one language and tone. A value, as
/// [Palette] is, so that Genies can be shown in another language as it can in other colours.
///
/// The texts are in a record for each part of the window, as whoever words a part finds its
/// texts together. A part knows the language it speaks, and each of its texts is a method named
/// after what it says in English, such as `YOUR_GENIES()`, which says it in that language. A text
/// assembled from something else, such as a count, takes that as its parameters, as languages
/// differ in how they assemble one.
///
/// A language is added as a constant of [Spoken]. Every text then switches over it without saying
/// it in that language yet, and the compiler lists each of them, until all are. [Tone] says how
/// Genies speaks to the user: playfully, as to someone talking to a genie, or technically, as to
/// someone configuring a sandbox.
public record Lang(Spoken spoken, Tone tone) {

    /// The languages Genies can speak.
    public enum Spoken {
        ENGLISH,
        GERMAN,
        SPANISH,
        JAPANESE,
        CHINESE;

        /// The language's name, as it calls itself, so that whoever speaks it finds it in any other.
        public String NAME_IN_ITSELF() {
            return switch (this) {
                case ENGLISH -> "English";
                case GERMAN -> "Deutsch";
                case SPANISH -> "Español";
                case JAPANESE -> "日本語";
                case CHINESE -> "中文";
            };
        }
    }

    /// How Genies speaks to the user.
    public enum Tone {
        /// For someone configuring and watching sandboxes, as with oillamp.
        TECHNICAL,
        /// For someone chatting with a genie, calling a podman sandbox a "Genie".
        PLAYFUL
    }

    /// The language's name, as it calls itself, so that whoever speaks it finds it in any other.
    public String NAME_IN_ITSELF() {
        return spoken.NAME_IN_ITSELF();
    }

    /// This language with another spoken language, keeping the tone.
    public Lang withSpoken(Spoken spoken) {
        return new Lang(spoken, tone);
    }

    /// This language with another tone, keeping the spoken language.
    public Lang withTone(Tone tone) {
        return new Lang(spoken, tone);
    }

    /// The app's name, as its window title and title bar say it.
    public String APP_NAME() {
        return tone == Tone.TECHNICAL ? "Oillamp - GUI" : "Genies";
    }

    /// The words of the window around the genies: the list of them, and what went wrong.
    public Window WINDOW() {
        return new Window(this);
    }

    /// The words of the header above a genie's pages, and what its lamp asks the user to allow.
    public Header HEADER() {
        return new Header(this);
    }

    /// The words of a genie's desktop, beside its chat.
    public Desktop DESKTOP() {
        return new Desktop(this);
    }

    /// The words of a genie's chat: the conversation, and the composer under it.
    public Chat CHAT() {
        return new Chat(this);
    }

    /// The words of the dialogs the window asks and tells the user things in.
    public Dialogs DIALOGS() {
        return new Dialogs(this);
    }

    /// The words of what can be done with a genie as a whole.
    public ActionsPage ACTIONS_PAGE() {
        return new ActionsPage(this);
    }

    /// The words of a genie's home, and linking its folders into the user's.
    public HomeFolders HOME_FOLDERS() {
        return new HomeFolders(this);
    }

    /// The words of what a genie may do on this computer, and what guards it.
    public HostAccessPage HOST_ACCESS_PAGE() {
        return new HostAccessPage(this);
    }

    /// The words of the part of a genie's access page that sets the model it answers with.
    public ModelPart MODEL_PART() {
        return new ModelPart(this);
    }

    /// The words of what a genie's lamp asked the user and told them, and of Genies' log.
    public NotificationsPage NOTIFICATIONS_PAGE() {
        return new NotificationsPage(this);
    }

    /// The words of the settings every genie shares, and the welcome above them.
    public SettingsPage SETTINGS_PAGE() {
        return new SettingsPage(this);
    }

    /// The words of when jobs wake a genie, and what they did.
    public SchedulePage SCHEDULE_PAGE() {
        return new SchedulePage(this);
    }

    /// The words of the moments a genie's home was saved at, and going back to one.
    public HistoryPage HISTORY_PAGE() {
        return new HistoryPage(this);
    }

    /// The words of the parts of the window that several pages share.
    public Parts PARTS() {
        return new Parts(this);
    }

    /// The words of days and spans of time, as the pages say them.
    public Dates DATES() {
        return new Dates(this);
    }

    /// Names as an English sentence lists them: "main", "main and docs", "a, b and c".
    private static String listedInEnglish(List<String> names) {
        return joined(names, ", ", " and ");
    }

    /// The same, as choices: "a, b or c".
    private static String eitherInEnglish(List<String> names) {
        return joined(names, ", ", " or ");
    }

    /// Names as a German sentence lists them: "main", "main und docs", "a, b und c".
    private static String listedInGerman(List<String> names) {
        return joined(names, ", ", " und ");
    }

    /// The same, as choices: "a, b oder c".
    private static String eitherInGerman(List<String> names) {
        return joined(names, ", ", " oder ");
    }

    /// Names as a Spanish sentence lists them: "main", "main y docs", "a, b y c".
    private static String listedInSpanish(List<String> names) {
        return joined(names, ", ", " y ");
    }

    /// The same, as choices: "a, b o c".
    private static String eitherInSpanish(List<String> names) {
        return joined(names, ", ", " o ");
    }

    /// Names as a Japanese sentence lists them: "a", "aとb", "a、b、c".
    private static String listedInJapanese(List<String> names) {
        return joined(names, "、", names.size() == 2 ? "と" : "、");
    }

    /// The same, as choices: "a、b、またはc".
    private static String eitherInJapanese(List<String> names) {
        return joined(names, "、", "、または");
    }

    /// Names as a Chinese sentence lists them: "a", "a和b", "a、b和c".
    private static String listedInChinese(List<String> names) {
        return joined(names, "、", "和");
    }

    /// The same, as choices: "a、b或c".
    private static String eitherInChinese(List<String> names) {
        return joined(names, "、", "或");
    }

    /// Names joined by `between`, the last two by `beforeTheLast`.
    private static String joined(List<String> names, String between, String beforeTheLast) {
        return names.size() < 2
            ? String.join("", names)
            : String.join(between, names.subList(0, names.size() - 1)) + beforeTheLast + names.getLast();
    }

    /// A time of day as Spanish says it after "a" or "desde": "las 09:00", but "la 01:00".
    private static String hourInSpanish(String time) {
        return (time.startsWith("01:") ? "la " : "las ") + time;
    }

    /// The words of the window around the genies: the list of them, and what went wrong.
    public record Window(Lang lang) {
        public String GENIE_NUMBERED(int number) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Sandbox " + number;
                    case GERMAN -> "Sandbox " + number;
                    case SPANISH -> "Sandbox " + number;
                    case JAPANESE -> "サンドボックス " + number;
                    case CHINESE -> "沙箱 " + number;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genie " + number;
                case GERMAN -> "Dschinn " + number;
                case SPANISH -> "Genio " + number;
                case JAPANESE -> "ジーニー " + number;
                case CHINESE -> "精灵 " + number;
            };
        }

        public String CANNOT_BE_A_MODELS_NAME(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + model + "\" cannot be a model's name: a model's name has no spaces, such as azure/gpt-6.1-sol";
                case GERMAN -> "„" + model + "“ kann kein Modellname sein: Ein Modellname hat keine Leerzeichen, etwa azure/gpt-6.1-sol";
                case SPANISH -> "«" + model + "» no puede ser el nombre de un modelo: el nombre de un modelo no lleva espacios, como azure/gpt-6.1-sol";
                case JAPANESE -> "「" + model + "」はモデル名にできません。モデル名には空白を含めません（例：azure/gpt-6.1-sol）";
                case CHINESE -> "“" + model + "”不能作为模型名称：模型名称不含空格，例如 azure/gpt-6.1-sol";
            };
        }

        public String THE_GENIES_LAMP_DID_NOT_START(String status) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox's lamp did not start (" + status + ")";
                    case GERMAN -> "Die Lampe der Sandbox ist nicht gestartet (" + status + ")";
                    case SPANISH -> "La lámpara del sandbox no se inició (" + status + ")";
                    case JAPANESE -> "サンドボックスのランプが起動しませんでした（" + status + "）";
                    case CHINESE -> "沙箱的灯没有启动（" + status + "）";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie's lamp did not start (" + status + ")";
                case GERMAN -> "Die Lampe des Dschinns ist nicht gestartet (" + status + ")";
                case SPANISH -> "La lámpara del genio no se encendió (" + status + ")";
                case JAPANESE -> "ジーニーのランプが起動しませんでした（" + status + "）";
                case CHINESE -> "精灵的神灯没有启动（" + status + "）";
            };
        }

        public String THE_GENIES_LAMP_DID_NOT_START_IN_TIME() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox's lamp did not start in time";
                    case GERMAN -> "Die Lampe der Sandbox ist nicht rechtzeitig gestartet";
                    case SPANISH -> "La lámpara del sandbox no se inició a tiempo";
                    case JAPANESE -> "サンドボックスのランプが時間内に起動しませんでした";
                    case CHINESE -> "沙箱的灯没有及时启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie's lamp did not start in time";
                case GERMAN -> "Die Lampe des Dschinns ist nicht rechtzeitig gestartet";
                case SPANISH -> "La lámpara del genio no se encendió a tiempo";
                case JAPANESE -> "ジーニーのランプが時間内に起動しませんでした";
                case CHINESE -> "精灵的神灯没有及时启动";
            };
        }

        public String ITS_LAMP_IS_LIT_BUT_GENIES_COULD_NOT_JOIN_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Its lamp is running, but Oillamp - GUI could not join it. It continues as it is; an oillamp of another version may have started it.";
                    case GERMAN -> "Seine Lampe läuft, aber Oillamp - GUI konnte sich nicht mit ihr verbinden. Sie läuft weiter, wie sie ist; vielleicht hat ein oillamp einer anderen Version sie gestartet.";
                    case SPANISH -> "Su lámpara está en marcha, pero Oillamp - GUI no pudo unirse a ella. Sigue como está; quizá la inició un oillamp de otra versión.";
                    case JAPANESE -> "ランプは起動していますが、Oillamp - GUI は接続できませんでした。ランプはそのまま動き続けます。別のバージョンの oillamp が起動したのかもしれません。";
                    case CHINESE -> "它的灯正在运行，但 Oillamp - GUI 无法连接。灯会保持原样继续运行；可能是另一个版本的 oillamp 启动了它。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Its lamp is lit, but Genies could not join it. It goes on as it is; "
                    + "an oillamp of another version may have lit it.";
                case GERMAN -> "Seine Lampe brennt, aber Genies konnte sich nicht mit ihr verbinden. Sie läuft weiter, wie sie ist; vielleicht hat ein oillamp einer anderen Version sie entzündet.";
                case SPANISH -> "Su lámpara está encendida, pero Genies no pudo unirse a ella. Sigue como está; quizá la encendió un oillamp de otra versión.";
                case JAPANESE -> "ランプは灯っていますが、Genies は接続できませんでした。ランプはそのまま動き続けます。別のバージョンの oillamp が灯したのかもしれません。";
                case CHINESE -> "它的神灯已点亮，但 Genies 无法连接。神灯会保持原样继续运行；可能是另一个版本的 oillamp 点亮了它。";
            };
        }

        public String ITS_LAMP_GOES_ON_AS_IT_IS(String reason) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> reason + ". Its lamp continues as it is.";
                    case GERMAN -> reason + ". Seine Lampe läuft weiter, wie sie ist.";
                    case SPANISH -> reason + ". Su lámpara sigue como está.";
                    case JAPANESE -> reason + "。ランプはそのまま動き続けます。";
                    case CHINESE -> reason + "。它的灯会保持原样继续运行。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> reason + ". Its lamp goes on as it is.";
                case GERMAN -> reason + ". Seine Lampe läuft weiter, wie sie ist.";
                case SPANISH -> reason + ". Su lámpara sigue como está.";
                case JAPANESE -> reason + "。ランプはそのまま動き続けます。";
                case CHINESE -> reason + "。它的神灯会保持原样继续运行。";
            };
        }

        public String THE_GENIES_SANDBOX_STOPPED(String detail) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox stopped: " + detail;
                    case GERMAN -> "Die Sandbox hat angehalten: " + detail;
                    case SPANISH -> "El sandbox se detuvo: " + detail;
                    case JAPANESE -> "サンドボックスが停止しました：" + detail;
                    case CHINESE -> "沙箱已停止：" + detail;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie's sandbox stopped: " + detail;
                case GERMAN -> "Die Sandbox des Dschinns hat angehalten: " + detail;
                case SPANISH -> "El sandbox del genio se detuvo: " + detail;
                case JAPANESE -> "ジーニーのサンドボックスが停止しました：" + detail;
                case CHINESE -> "精灵的沙箱已停止：" + detail;
            };
        }

        public String LIGHTING_THE_LAMP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "starting the lamp";
                    case GERMAN -> "startet die Lampe";
                    case SPANISH -> "iniciando la lámpara";
                    case JAPANESE -> "ランプを起動しています";
                    case CHINESE -> "正在启动灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "lighting the lamp";
                case GERMAN -> "entzündet die Lampe";
                case SPANISH -> "encendiendo la lámpara";
                case JAPANESE -> "ランプを灯しています";
                case CHINESE -> "正在点亮神灯";
            };
        }

        public String JOINING_ITS_LAMP_LIT_ELSEWHERE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "joining its lamp, started elsewhere";
                    case GERMAN -> "verbindet sich mit seiner Lampe, die anderswo gestartet wurde";
                    case SPANISH -> "uniéndose a su lámpara, iniciada en otro sitio";
                    case JAPANESE -> "ほかの場所で起動されたランプに接続しています";
                    case CHINESE -> "正在连接在别处启动的灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "joining its lamp, lit elsewhere";
                case GERMAN -> "verbindet sich mit seiner Lampe, die anderswo entzündet wurde";
                case SPANISH -> "uniéndose a su lámpara, encendida en otro sitio";
                case JAPANESE -> "ほかの場所で灯されたランプに接続しています";
                case CHINESE -> "正在连接在别处点亮的神灯";
            };
        }

        public String JOINING_ITS_LAMP_WHICH_WAS_LEFT_RUNNING() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "joining its lamp, which was left running";
                    case GERMAN -> "verbindet sich mit seiner Lampe, die weiterlief";
                    case SPANISH -> "uniéndose a su lámpara, que siguió en marcha";
                    case JAPANESE -> "動かしたままだったランプに接続しています";
                    case CHINESE -> "正在连接仍在运行的灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "joining its lamp, which was left running";
                case GERMAN -> "verbindet sich mit seiner Lampe, die weiterlief";
                case SPANISH -> "uniéndose a su lámpara, que siguió en marcha";
                case JAPANESE -> "動かしたままだったランプに接続しています";
                case CHINESE -> "正在连接一直在运行的神灯";
            };
        }

        public String CHECKING_THIS_COMPUTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "checking this computer";
                case GERMAN -> "prüft diesen Rechner";
                case SPANISH -> "comprobando este equipo";
                case JAPANESE -> "このコンピューターを確認しています";
                case CHINESE -> "正在检查这台电脑";
            };
        }

        public String PREPARING_THE_LAMP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "preparing the lamp";
                    case GERMAN -> "bereitet die Lampe vor";
                    case SPANISH -> "preparando la lámpara";
                    case JAPANESE -> "ランプを準備しています";
                    case CHINESE -> "正在准备灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "preparing the lamp";
                case GERMAN -> "bereitet die Lampe vor";
                case SPANISH -> "preparando la lámpara";
                case JAPANESE -> "ランプを準備しています";
                case CHINESE -> "正在准备神灯";
            };
        }

        public String CHECKING_THE_SANDBOX_IMAGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "checking the sandbox image";
                case GERMAN -> "prüft das Sandbox-Image";
                case SPANISH -> "comprobando la imagen del sandbox";
                case JAPANESE -> "サンドボックスのイメージを確認しています";
                case CHINESE -> "正在检查沙箱镜像";
            };
        }

        public String MAKING_THE_SANDBOX_THE_FIRST_TIME_TAKES_SEVERAL_MINUTES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "creating the sandbox; the first time takes several minutes";
                    case GERMAN -> "legt die Sandbox an; beim ersten Mal dauert das einige Minuten";
                    case SPANISH -> "creando el sandbox; la primera vez tarda varios minutos";
                    case JAPANESE -> "サンドボックスを作成しています。初回は数分かかります";
                    case CHINESE -> "正在创建沙箱；第一次需要几分钟";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "making the sandbox; the first time takes several minutes";
                case GERMAN -> "legt die Sandbox an; beim ersten Mal dauert das einige Minuten";
                case SPANISH -> "creando el sandbox; la primera vez tarda varios minutos";
                case JAPANESE -> "サンドボックスを作成しています。初回は数分かかります";
                case CHINESE -> "正在创建沙箱；第一次需要几分钟";
            };
        }

        public String MAKING_THE_SANDBOX_STEP(int step, int of) {
            return switch (lang.spoken()) {
                case ENGLISH -> (lang.tone() == Tone.TECHNICAL ? "creating" : "making") + " the sandbox, step " + step + " of " + of + "; this happens once and takes several minutes";
                case GERMAN -> "legt die Sandbox an, Schritt " + step + " von " + of + "; das passiert nur einmal und dauert einige Minuten";
                case SPANISH -> "creando el sandbox, paso " + step + " de " + of + "; solo ocurre una vez y tarda varios minutos";
                case JAPANESE -> "サンドボックスを作成しています（" + step + " / " + of + "）。最初の一回だけで、数分かかります";
                case CHINESE -> "正在创建沙箱，第 " + step + " 步，共 " + of + " 步；只需进行一次，要几分钟";
            };
        }

        public String STARTING_THE_SANDBOX() {
            return switch (lang.spoken()) {
                case ENGLISH -> "starting the sandbox";
                case GERMAN -> "startet die Sandbox";
                case SPANISH -> "iniciando el sandbox";
                case JAPANESE -> "サンドボックスを起動しています";
                case CHINESE -> "正在启动沙箱";
            };
        }

        public String WAKING_THE_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "starting the sandbox";
                    case GERMAN -> "startet die Sandbox";
                    case SPANISH -> "iniciando el sandbox";
                    case JAPANESE -> "サンドボックスを起動しています";
                    case CHINESE -> "正在启动沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "waking the genie";
                case GERMAN -> "weckt den Dschinn";
                case SPANISH -> "despertando al genio";
                case JAPANESE -> "ジーニーを起こしています";
                case CHINESE -> "正在唤醒精灵";
            };
        }

        public String READY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "ready";
                case GERMAN -> "bereit";
                case SPANISH -> "listo";
                case JAPANESE -> "待機中";
                case CHINESE -> "就绪";
            };
        }

        public String PUTTING_OUT_THE_LAMP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "stopping the lamp";
                    case GERMAN -> "stoppt die Lampe";
                    case SPANISH -> "deteniendo la lámpara";
                    case JAPANESE -> "ランプを停止しています";
                    case CHINESE -> "正在停止灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "putting out the lamp";
                case GERMAN -> "löscht die Lampe";
                case SPANISH -> "apagando la lámpara";
                case JAPANESE -> "ランプを消しています";
                case CHINESE -> "正在熄灭神灯";
            };
        }

        public String ITS_FOLDER_IS_GONE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "its lamp folder is missing";
                    case GERMAN -> "Lamp-Ordner fehlt";
                    case SPANISH -> "falta la carpeta de su lámpara";
                    case JAPANESE -> "ランプのフォルダーがありません";
                    case CHINESE -> "灯文件夹不见了";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "its folder is gone";
                case GERMAN -> "Ordner ist weg";
                case SPANISH -> "su carpeta ya no está";
                case JAPANESE -> "フォルダーがありません";
                case CHINESE -> "文件夹不见了";
            };
        }

        public String ASLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "stopped";
                    case GERMAN -> "gestoppt";
                    case SPANISH -> "detenido";
                    case JAPANESE -> "停止中";
                    case CHINESE -> "已停止";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "asleep";
                case GERMAN -> "schläft";
                case SPANISH -> "dormido";
                case JAPANESE -> "眠っています";
                case CHINESE -> "休眠中";
            };
        }

        public String THINKING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "thinking";
                case GERMAN -> "denkt nach";
                case SPANISH -> "pensando";
                case JAPANESE -> "考え中";
                case CHINESE -> "思考中";
            };
        }

        public String USING(String tool) {
            return switch (lang.spoken()) {
                case ENGLISH -> "using " + tool;
                case GERMAN -> "benutzt " + tool;
                case SPANISH -> "usando " + tool;
                case JAPANESE -> tool + " を使っています";
                case CHINESE -> "正在使用 " + tool;
            };
        }

        public String WRITING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "writing";
                case GERMAN -> "schreibt";
                case SPANISH -> "escribiendo";
                case JAPANESE -> "書いています";
                case CHINESE -> "正在撰写";
            };
        }

        public String NEW_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "New sandbox";
                    case GERMAN -> "Neue Sandbox";
                    case SPANISH -> "Nuevo sandbox";
                    case JAPANESE -> "新しいサンドボックス";
                    case CHINESE -> "新建沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "New genie";
                case GERMAN -> "Neuer Dschinn";
                case SPANISH -> "Nuevo genio";
                case JAPANESE -> "新しいジーニー";
                case CHINESE -> "新建精灵";
            };
        }

        public String A_NEW_GENIE_WITH_A_SANDBOXED_DESKTOP_OF_ITS_OWN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "A new sandbox, with a desktop of its own";
                    case GERMAN -> "Eine neue Sandbox mit einem eigenen Desktop";
                    case SPANISH -> "Un sandbox nuevo, con su propio escritorio";
                    case JAPANESE -> "専用のデスクトップを持つ、新しいサンドボックス";
                    case CHINESE -> "新的沙箱，拥有自己的桌面";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "A new genie, with a sandboxed desktop of its own";
                case GERMAN -> "Ein neuer Dschinn mit einem eigenen Desktop in einer Sandbox";
                case SPANISH -> "Un genio nuevo, con su propio escritorio aislado";
                case JAPANESE -> "専用のデスクトップをサンドボックス内に持つ、新しいジーニー";
                case CHINESE -> "新的精灵，拥有自己的沙箱桌面";
            };
        }

        public String SETTINGS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Settings";
                case GERMAN -> "Einstellungen";
                case SPANISH -> "Ajustes";
                case JAPANESE -> "設定";
                case CHINESE -> "设置";
            };
        }

        public String SETTINGS_THE_MODEL_EVERY_GENIE_USES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Settings: the model every sandbox uses. Pressed again, back to the sandbox";
                    case GERMAN -> "Einstellungen: das Modell, das alle Sandboxes nutzen. Ein zweiter Klick führt zurück zur Sandbox";
                    case SPANISH -> "Ajustes: el modelo que usan todos los sandboxes. Púlsalo otra vez para volver al sandbox";
                    case JAPANESE -> "設定：すべてのサンドボックスが使うモデル。もう一度押すとサンドボックスに戻ります";
                    case CHINESE -> "设置：所有沙箱使用的模型。再按一次即可回到沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Settings: the model every genie uses. Pressed again, back to the genie";
                case GERMAN -> "Einstellungen: das Modell, das alle Dschinns nutzen. Ein zweiter Klick führt zurück zum Dschinn";
                case SPANISH -> "Ajustes: el modelo que usan todos los genios. Púlsalo otra vez para volver al genio";
                case JAPANESE -> "設定：すべてのジーニーが使うモデル。もう一度押すとジーニーに戻ります";
                case CHINESE -> "设置：所有精灵使用的模型。再按一次即可回到精灵";
            };
        }

        public String YOUR_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "YOUR SANDBOXES";
                    case GERMAN -> "DEINE SANDBOXES";
                    case SPANISH -> "TUS SANDBOXES";
                    case JAPANESE -> "サンドボックス";
                    case CHINESE -> "我的沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "YOUR GENIES";
                case GERMAN -> "DEINE DSCHINNS";
                case SPANISH -> "TUS GENIOS";
                case JAPANESE -> "ジーニー";
                case CHINESE -> "我的精灵";
            };
        }

        public String DRAG_TO_SEE_MORE_OF_YOUR_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Drag to see more sandboxes, or up to collapse them";
                    case GERMAN -> "Ziehen, um mehr Sandboxes zu sehen, oder ganz nach oben, um sie einzuklappen";
                    case SPANISH -> "Arrastra para ver más sandboxes, o hasta arriba para plegarlos";
                    case JAPANESE -> "ドラッグするとサンドボックスをもっと表示します。上端までドラッグすると折りたたみます";
                    case CHINESE -> "拖动以显示更多沙箱，拖到顶部可将其收起";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Drag to see more of your genies, or up to fold them away";
                case GERMAN -> "Ziehen, um mehr Dschinns zu sehen, oder ganz nach oben, um sie einzuklappen";
                case SPANISH -> "Arrastra para ver más genios, o hasta arriba para plegarlos";
                case JAPANESE -> "ドラッグするとジーニーをもっと表示します。上端までドラッグすると折りたたみます";
                case CHINESE -> "拖动以显示更多精灵，拖到顶部可将其收起";
            };
        }

        public String DRAG_TO_MAKE_THE_LIST_OF_GENIES_WIDER_OR_NARROWER() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Drag to resize the list of sandboxes, or all the way left to hide it. Double-click to let Oillamp - GUI pick its width";
                    case GERMAN -> "Ziehen, um die Liste der Sandboxes breiter oder schmaler zu machen, oder ganz nach links, um sie auszublenden. Doppelklicken, damit Oillamp - GUI die Breite wählt";
                    case SPANISH -> "Arrastra para cambiar el ancho de la lista de sandboxes, o hasta la izquierda para ocultarla. Doble clic para que Oillamp - GUI elija su ancho";
                    case JAPANESE -> "ドラッグするとサンドボックスの一覧の幅を変えます。左端までドラッグすると隠します。ダブルクリックすると Oillamp - GUI が幅を選びます";
                    case CHINESE -> "拖动以调整沙箱列表的宽度，拖到最左侧可将其隐藏。双击则由 Oillamp - GUI 选择宽度";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Drag to make the list of your genies wider or narrower, or all the way left to hide it."
                    + " Double-click to let Genies pick its width";
                case GERMAN -> "Ziehen, um die Liste deiner Dschinns breiter oder schmaler zu machen, oder ganz nach links, um sie auszublenden. Doppelklicken, damit Genies die Breite wählt";
                case SPANISH -> "Arrastra para ensanchar o estrechar la lista de tus genios, o hasta la izquierda para ocultarla. Doble clic para que Genies elija su ancho";
                case JAPANESE -> "ドラッグするとジーニーの一覧の幅を変えます。左端までドラッグすると隠します。ダブルクリックすると Genies が幅を選びます";
                case CHINESE -> "拖动以加宽或收窄精灵列表，拖到最左侧可将其隐藏。双击则由 Genies 选择宽度";
            };
        }

        public String ADD_A_LAMP_FROM_ELSEWHERE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Add a lamp from elsewhere…";
                    case GERMAN -> "Lampe von anderswo hinzufügen…";
                    case SPANISH -> "Añadir una lámpara de otro sitio…";
                    case JAPANESE -> "ほかの場所のランプを追加…";
                    case CHINESE -> "添加其他位置的灯…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Add a lamp from elsewhere…";
                case GERMAN -> "Lampe von anderswo hinzufügen…";
                case SPANISH -> "Añadir una lámpara de otro sitio…";
                case JAPANESE -> "ほかの場所のランプを追加…";
                case CHINESE -> "添加其他位置的神灯…";
            };
        }

        public String SHOW_A_LAMP_YOU_MADE_WITH_OILLAMP_AT_HERE_TOO() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Show a lamp created with `oillamp at` here too. Oillamp - GUI finds running lamps automatically";
                    case GERMAN -> "Eine mit `oillamp at` erstellte Lampe auch hier zeigen. Laufende Lampen findet Oillamp - GUI von selbst";
                    case SPANISH -> "Muestra aquí también una lámpara creada con `oillamp at`. Oillamp - GUI encuentra solo las que están en marcha";
                    case JAPANESE -> "`oillamp at` で作成したランプをここにも表示します。起動中のランプは Oillamp - GUI が自動で見つけます";
                    case CHINESE -> "把用 `oillamp at` 创建的灯也显示在这里。正在运行的灯 Oillamp - GUI 会自动找到";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Show a lamp you made with `oillamp at` here too. Genies finds those that are lit by itself";
                case GERMAN -> "Eine Lampe, die du mit `oillamp at` angelegt hast, auch hier zeigen. Brennende Lampen findet Genies von selbst";
                case SPANISH -> "Muestra aquí también una lámpara que creaste con `oillamp at`. Genies encuentra solo las que están encendidas";
                case JAPANESE -> "`oillamp at` で作ったランプをここにも表示します。点灯中のランプは Genies が自動で見つけます";
                case CHINESE -> "把你用 `oillamp at` 创建的神灯也显示在这里。已点亮的神灯 Genies 会自动找到";
            };
        }

        public String THINGS_WENT_WRONG(int count) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> count == 1 ? "1 error" : count + " errors";
                    case GERMAN -> count == 1 ? "1 Fehler" : count + " Fehler";
                    case SPANISH -> count == 1 ? "1 error" : count + " errores";
                    case JAPANESE -> count == 1 ? "1 件のエラー" : count + " 件のエラー";
                    case CHINESE -> count == 1 ? "1 个错误" : count + " 个错误";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> count == 1 ? "Something went wrong" : count + " things went wrong";
                case GERMAN -> count == 1 ? "Etwas ist schiefgelaufen" : count + " Dinge sind schiefgelaufen";
                case SPANISH -> count == 1 ? "Algo salió mal" : count + " cosas salieron mal";
                case JAPANESE -> count == 1 ? "問題が発生しました" : count + " 件の問題が発生しました";
                case CHINESE -> count == 1 ? "出了点问题" : "出了 " + count + " 个问题";
            };
        }

        public String GENIES_CARRIED_ON_CLICK_TO_SEE_WHAT_HAPPENED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI kept running. Click to see what happened";
                    case GERMAN -> "Oillamp - GUI läuft weiter. Klicken, um zu sehen, was passiert ist";
                    case SPANISH -> "Oillamp - GUI siguió funcionando. Haz clic para ver qué pasó";
                    case JAPANESE -> "Oillamp - GUI は動作を続けています。クリックすると何が起きたかを表示します";
                    case CHINESE -> "Oillamp - GUI 仍在正常运行。点击查看发生了什么";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies carried on. Click to see what happened";
                case GERMAN -> "Genies läuft weiter. Klicken, um zu sehen, was passiert ist";
                case SPANISH -> "Genies sigue funcionando. Haz clic para ver qué pasó";
                case JAPANESE -> "Genies は動作を続けています。クリックすると何が起きたかを表示します";
                case CHINESE -> "Genies 仍在正常运行。点击查看发生了什么";
            };
        }

        public String LAMPS_FROM_ELSEWHERE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "LAMPS FROM ELSEWHERE";
                    case GERMAN -> "LAMPEN VON ANDERSWO";
                    case SPANISH -> "LÁMPARAS DE OTROS SITIOS";
                    case JAPANESE -> "ほかの場所のランプ";
                    case CHINESE -> "其他位置的灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "LAMPS FROM ELSEWHERE";
                case GERMAN -> "LAMPEN VON ANDERSWO";
                case SPANISH -> "LÁMPARAS DE OTROS SITIOS";
                case JAPANESE -> "ほかの場所のランプ";
                case CHINESE -> "其他位置的神灯";
            };
        }

        public String LAMPS_SOMEONE_LIT_WITH_OILLAMP_AT_OUTSIDE_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Lamps started with `oillamp at` outside Oillamp - GUI. Oillamp - GUI leaves them as they are";
                    case GERMAN -> "Lampen, die jemand außerhalb von Oillamp - GUI mit `oillamp at` gestartet hat. Oillamp - GUI lässt sie, wie sie sind";
                    case SPANISH -> "Lámparas que alguien inició con `oillamp at`, fuera de Oillamp - GUI. Oillamp - GUI las deja tal como están";
                    case JAPANESE -> "Oillamp - GUI の外で `oillamp at` によって起動されたランプです。Oillamp - GUI はそのままにしておきます";
                    case CHINESE -> "有人在 Oillamp - GUI 之外用 `oillamp at` 启动的灯。Oillamp - GUI 不会改动它们";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Lamps someone lit with `oillamp at`, outside Genies. Genies leaves them as they are";
                case GERMAN -> "Lampen, die jemand außerhalb von Genies mit `oillamp at` entzündet hat. Genies lässt sie, wie sie sind";
                case SPANISH -> "Lámparas que alguien encendió con `oillamp at`, fuera de Genies. Genies las deja tal como están";
                case JAPANESE -> "Genies の外で `oillamp at` によって点灯されたランプです。Genies はそのままにしておきます";
                case CHINESE -> "有人在 Genies 之外用 `oillamp at` 点亮的神灯。Genies 不会改动它们";
            };
        }

        public String GENIE_STATUS_AND_WHAT_IT_SHOWS_RIGHT_CLICK_FOR_MORE(String name, String status, String showing) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " — " + status + (showing.isEmpty() ? "" : ". Showing: " + showing) + ". Right-click for more.";
                    case GERMAN -> name + " — " + status + (showing.isEmpty() ? "" : ". Angezeigt: " + showing) + ". Rechtsklick für mehr.";
                    case SPANISH -> name + " — " + status + (showing.isEmpty() ? "" : ". Mostrando: " + showing) + ". Clic derecho para más opciones.";
                    case JAPANESE -> name + " — " + status + (showing.isEmpty() ? "" : "。表示中：" + showing) + "。右クリックでその他の操作ができます。";
                    case CHINESE -> name + " — " + status + (showing.isEmpty() ? "" : "。正在显示：" + showing) + "。右键单击可进行更多操作。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " — " + status + (showing.isEmpty() ? "" : ". Shows you: " + showing) + ". Right-click for more.";
                case GERMAN -> name + " — " + status + (showing.isEmpty() ? "" : ". Zeigt dir: " + showing) + ". Rechtsklick für mehr.";
                case SPANISH -> name + " — " + status + (showing.isEmpty() ? "" : ". Te muestra: " + showing) + ". Clic derecho para más opciones.";
                case JAPANESE -> name + " — " + status + (showing.isEmpty() ? "" : "。表示中：" + showing) + "。右クリックでその他の操作ができます。";
                case CHINESE -> name + " — " + status + (showing.isEmpty() ? "" : "。正在展示：" + showing) + "。右键单击可进行更多操作。";
            };
        }

        public String ASKS_YOU_TO_ALLOW_SOMETHING() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "requests permission";
                    case GERMAN -> "fordert eine Berechtigung an";
                    case SPANISH -> "solicita permiso";
                    case JAPANESE -> "許可を求めています";
                    case CHINESE -> "正在请求许可";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "asks you to allow something";
                case GERMAN -> "bittet dich um eine Erlaubnis";
                case SPANISH -> "te pide permiso para algo";
                case JAPANESE -> "許可を求めています";
                case CHINESE -> "正在请求你的许可";
            };
        }

        public String MAY_REACH_THIS_COMPUTER() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "has host access";
                    case GERMAN -> "hat Zugriff auf diesen Rechner";
                    case SPANISH -> "tiene acceso a este equipo";
                    case JAPANESE -> "このコンピューターへのアクセス権があります";
                    case CHINESE -> "拥有主机访问权限";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "may reach this computer";
                case GERMAN -> "darf auf diesen Rechner zugreifen";
                case SPANISH -> "puede acceder a este equipo";
                case JAPANESE -> "このコンピューターにアクセスできます";
                case CHINESE -> "可以访问这台电脑";
            };
        }

        public String SHOWS_YOU(String showing) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "showing: " + showing;
                    case GERMAN -> "zeigt: " + showing;
                    case SPANISH -> "mostrando: " + showing;
                    case JAPANESE -> "表示中：" + showing;
                    case CHINESE -> "正在显示：" + showing;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "shows you: " + showing;
                case GERMAN -> "zeigt dir: " + showing;
                case SPANISH -> "te muestra: " + showing;
                case JAPANESE -> "表示中：" + showing;
                case CHINESE -> "正在展示：" + showing;
            };
        }

        public String SHOW_THIS_GENIES_CONVERSATIONS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Show this sandbox's conversations";
                    case GERMAN -> "Die Gespräche dieser Sandbox zeigen";
                    case SPANISH -> "Mostrar las conversaciones de este sandbox";
                    case JAPANESE -> "このサンドボックスとの会話を表示";
                    case CHINESE -> "显示此沙箱的对话";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Show this genie's conversations";
                case GERMAN -> "Die Gespräche dieses Dschinns zeigen";
                case SPANISH -> "Mostrar las conversaciones de este genio";
                case JAPANESE -> "このジーニーとの会話を表示";
                case CHINESE -> "显示与此精灵的对话";
            };
        }

        public String FOLD_THIS_GENIES_CONVERSATIONS_AWAY() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Collapse this sandbox's conversations";
                    case GERMAN -> "Die Gespräche dieser Sandbox einklappen";
                    case SPANISH -> "Plegar las conversaciones de este sandbox";
                    case JAPANESE -> "このサンドボックスとの会話を折りたたむ";
                    case CHINESE -> "收起此沙箱的对话";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Fold this genie's conversations away";
                case GERMAN -> "Die Gespräche dieses Dschinns einklappen";
                case SPANISH -> "Plegar las conversaciones de este genio";
                case JAPANESE -> "このジーニーとの会話を折りたたむ";
                case CHINESE -> "收起与此精灵的对话";
            };
        }

        public String SCHEDULED_RUNS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count == 0 ? "" : count == 1 ? "1 scheduled run" : count + " scheduled runs";
                case GERMAN -> count == 0 ? "" : count == 1 ? "1 geplanter Lauf" : count + " geplante Läufe";
                case SPANISH -> count == 0 ? "" : count == 1 ? "1 ejecución programada" : count + " ejecuciones programadas";
                case JAPANESE -> count == 0 ? "" : "スケジュール実行 " + count + " 件";
                case CHINESE -> count == 0 ? "" : count + " 次计划运行";
            };
        }

        public String SHOW_OR_HIDE_THE_CONVERSATIONS_OF_SCHEDULED_JOBS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Show or hide the conversations from this sandbox's scheduled job runs";
                    case GERMAN -> "Die Gespräche zeigen oder ausblenden, die bei den geplanten Aufträgen dieser Sandbox entstanden sind";
                    case SPANISH -> "Mostrar u ocultar las conversaciones de las ejecuciones programadas de este sandbox";
                    case JAPANESE -> "このサンドボックスのスケジュール済みジョブの実行時の会話を表示／非表示";
                    case CHINESE -> "显示或隐藏此沙箱计划任务运行时的对话";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Show or hide the conversations the runs of this genie's scheduled jobs had";
                case GERMAN -> "Die Gespräche zeigen oder ausblenden, die dieser Dschinn bei seinen geplanten Aufträgen geführt hat";
                case SPANISH -> "Mostrar u ocultar las conversaciones que tuvo este genio al hacer sus tareas programadas";
                case JAPANESE -> "このジーニーがスケジュールされたジョブを実行したときの会話を表示／非表示";
                case CHINESE -> "显示或隐藏此精灵执行计划任务时的对话";
            };
        }

        public String CONVERSATIONS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count == 0 ? "no conversations yet" : count == 1 ? "1 conversation" : count + " conversations";
                case GERMAN -> count == 0 ? "noch keine Gespräche" : count == 1 ? "1 Gespräch" : count + " Gespräche";
                case SPANISH -> count == 0 ? "aún no hay conversaciones" : count == 1 ? "1 conversación" : count + " conversaciones";
                case JAPANESE -> count == 0 ? "まだ会話はありません" : "会話 " + count + " 件";
                case CHINESE -> count == 0 ? "还没有对话" : count + " 个对话";
            };
        }

        public String SHOW_OR_HIDE_YOUR_CONVERSATIONS_WITH_THIS_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Show or hide your conversations with this sandbox";
                    case GERMAN -> "Deine Gespräche mit dieser Sandbox zeigen oder ausblenden";
                    case SPANISH -> "Mostrar u ocultar tus conversaciones con este sandbox";
                    case JAPANESE -> "このサンドボックスとの会話を表示／非表示";
                    case CHINESE -> "显示或隐藏你与此沙箱的对话";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Show or hide your conversations with this genie";
                case GERMAN -> "Deine Gespräche mit diesem Dschinn zeigen oder ausblenden";
                case SPANISH -> "Mostrar u ocultar tus conversaciones con este genio";
                case JAPANESE -> "このジーニーとの会話を表示／非表示";
                case CHINESE -> "显示或隐藏你与此精灵的对话";
            };
        }

        public String START_A_NEW_CONVERSATION_WITH_THIS_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start a new conversation with this sandbox; the others are kept";
                    case GERMAN -> "Ein neues Gespräch mit dieser Sandbox beginnen; die anderen bleiben erhalten";
                    case SPANISH -> "Empezar una conversación nueva con este sandbox; las demás se conservan";
                    case JAPANESE -> "このサンドボックスと新しい会話を始めます。ほかの会話は残ります";
                    case CHINESE -> "与此沙箱开始新对话，其他对话都会保留";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Start a new conversation with this genie; the others are kept";
                case GERMAN -> "Ein neues Gespräch mit diesem Dschinn beginnen; die anderen bleiben erhalten";
                case SPANISH -> "Empezar una conversación nueva con este genio; las demás se conservan";
                case JAPANESE -> "このジーニーと新しい会話を始めます。ほかの会話は残ります";
                case CHINESE -> "与此精灵开始新对话，其他对话都会保留";
            };
        }

        public String DELETE_THE_CONVERSATION_THIS_GENIE_IS_IN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Delete the conversation this sandbox is in, with all its branches";
                    case GERMAN -> "Das Gespräch, in dem diese Sandbox gerade ist, mit allen Zweigen löschen";
                    case SPANISH -> "Eliminar la conversación en la que está este sandbox, con todas sus ramas";
                    case JAPANESE -> "このサンドボックスが今いる会話を、すべての分岐ごと削除します";
                    case CHINESE -> "删除此沙箱当前所在的对话及其所有分支";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete the conversation this genie is in, with all its branches";
                case GERMAN -> "Das Gespräch, in dem dieser Dschinn gerade ist, mit allen Zweigen löschen";
                case SPANISH -> "Eliminar la conversación en la que está este genio, con todas sus ramas";
                case JAPANESE -> "このジーニーが今いる会話を、すべての分岐ごと削除します";
                case CHINESE -> "删除此精灵当前所在的对话及其所有分支";
            };
        }

        public String ITS_FIRST_QUESTION_WAS_ASKED_DIFFERENTLY() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "its first question was edited";
                    case GERMAN -> "die erste Frage wurde bearbeitet";
                    case SPANISH -> "su primera pregunta se editó";
                    case JAPANESE -> "最初の質問を編集しました";
                    case CHINESE -> "第一个问题已被编辑";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "its first question was asked differently";
                case GERMAN -> "die erste Frage wurde anders gestellt";
                case SPANISH -> "su primera pregunta se planteó de otra forma";
                case JAPANESE -> "最初の質問を言い換えました";
                case CHINESE -> "第一个问题换了种问法";
            };
        }

        public String QUESTIONS_THEN_ASKED_DIFFERENTLY(int questions, int differently) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> (questions == 1 ? "one question" : questions + " questions") + (differently == 0 ? "" : ", then edited " + (differently == 1 ? "once" : differently + " times"));
                    case GERMAN -> (questions == 1 ? "eine Frage" : questions + " Fragen") + (differently == 0 ? "" : ", dann " + (differently == 1 ? "einmal" : differently + "-mal") + " bearbeitet");
                    case SPANISH -> (questions == 1 ? "una pregunta" : questions + " preguntas") + (differently == 0 ? "" : ", luego editada " + (differently == 1 ? "una vez" : differently + " veces"));
                    case JAPANESE -> "質問 " + questions + " 件" + (differently == 0 ? "" : "、編集 " + differently + " 回");
                    case CHINESE -> questions + " 个问题" + (differently == 0 ? "" : "，之后编辑了 " + differently + " 次");
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    (questions == 1 ? "one question" : questions + " questions")
                    + (differently == 0 ? "" : ", then asked differently " + (differently == 1 ? "once" : differently + " times"));
                case GERMAN -> (questions == 1 ? "eine Frage" : questions + " Fragen") + (differently == 0 ? "" : ", dann " + (differently == 1 ? "einmal" : differently + "-mal") + " anders gestellt");
                case SPANISH -> (questions == 1 ? "una pregunta" : questions + " preguntas") + (differently == 0 ? "" : ", luego planteada de otra forma " + (differently == 1 ? "una vez" : differently + " veces"));
                case JAPANESE -> "質問 " + questions + " 件" + (differently == 0 ? "" : "、言い換え " + differently + " 回");
                case CHINESE -> questions + " 个问题" + (differently == 0 ? "" : "，之后换了 " + differently + " 次问法");
            };
        }

        public String DRAG_TO_MAKE_THIS_LIST_TALLER_OR_SHORTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Drag to make this list taller or shorter";
                case GERMAN -> "Ziehen, um diese Liste höher oder niedriger zu machen";
                case SPANISH -> "Arrastra para hacer esta lista más alta o más baja";
                case JAPANESE -> "ドラッグしてこのリストの高さを変えます";
                case CHINESE -> "拖动以调整此列表的高度";
            };
        }

        public String HIDE_YOUR_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Hide sandboxes";
                    case GERMAN -> "Sandboxes ausblenden";
                    case SPANISH -> "Ocultar sandboxes";
                    case JAPANESE -> "サンドボックスを隠す";
                    case CHINESE -> "隐藏沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Hide your genies";
                case GERMAN -> "Deine Dschinns ausblenden";
                case SPANISH -> "Ocultar tus genios";
                case JAPANESE -> "ジーニーの一覧を隠す";
                case CHINESE -> "隐藏精灵列表";
            };
        }

        public String SHOW_YOUR_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Show sandboxes";
                    case GERMAN -> "Sandboxes zeigen";
                    case SPANISH -> "Mostrar sandboxes";
                    case JAPANESE -> "サンドボックスを表示";
                    case CHINESE -> "显示沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Show your genies";
                case GERMAN -> "Deine Dschinns zeigen";
                case SPANISH -> "Mostrar tus genios";
                case JAPANESE -> "ジーニーの一覧を表示";
                case CHINESE -> "显示精灵列表";
            };
        }

        public String RENAME_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Rename…";
                case GERMAN -> "Umbenennen…";
                case SPANISH -> "Cambiar el nombre…";
                case JAPANESE -> "名前を変更…";
                case CHINESE -> "重命名…";
            };
        }

        public String NEW_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New conversation";
                case GERMAN -> "Neues Gespräch";
                case SPANISH -> "Nueva conversación";
                case JAPANESE -> "新しい会話";
                case CHINESE -> "新对话";
            };
        }

        public String SAVE_NOW_ELLIPSIS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Save snapshot…";
                    case GERMAN -> "Snapshot sichern…";
                    case SPANISH -> "Guardar instantánea…";
                    case JAPANESE -> "スナップショットを保存…";
                    case CHINESE -> "保存快照…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Save now…";
                case GERMAN -> "Jetzt sichern…";
                case SPANISH -> "Guardar ahora…";
                case JAPANESE -> "今すぐ保存…";
                case CHINESE -> "立即保存…";
            };
        }

        public String LINK_ITS_WORKSPACE_INTO(String folder) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Link its workspace into " + folder;
                case GERMAN -> "Arbeitsbereich in " + folder + " verknüpfen";
                case SPANISH -> "Enlazar su espacio de trabajo en " + folder;
                case JAPANESE -> "ワークスペースを " + folder + " にリンク";
                case CHINESE -> "将其工作区链接到 " + folder;
            };
        }

        public String SLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop sandbox";
                    case GERMAN -> "Sandbox stoppen";
                    case SPANISH -> "Detener sandbox";
                    case JAPANESE -> "サンドボックスを停止";
                    case CHINESE -> "停止沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Sleep";
                case GERMAN -> "Schlafen legen";
                case SPANISH -> "Dormir";
                case JAPANESE -> "眠らせる";
                case CHINESE -> "休眠";
            };
        }

        public String WAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start sandbox";
                    case GERMAN -> "Sandbox starten";
                    case SPANISH -> "Iniciar sandbox";
                    case JAPANESE -> "サンドボックスを起動";
                    case CHINESE -> "启动沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Wake";
                case GERMAN -> "Wecken";
                case SPANISH -> "Despertar";
                case JAPANESE -> "起こす";
                case CHINESE -> "唤醒";
            };
        }

        public String TRY_WAKING_AGAIN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Try starting again";
                    case GERMAN -> "Noch einmal starten";
                    case SPANISH -> "Intentar iniciarlo otra vez";
                    case JAPANESE -> "もう一度起動する";
                    case CHINESE -> "再次尝试启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Try waking again";
                case GERMAN -> "Noch einmal wecken";
                case SPANISH -> "Intentar despertarlo otra vez";
                case JAPANESE -> "もう一度起こす";
                case CHINESE -> "再次尝试唤醒";
            };
        }

        public String REMOVE_FROM_GENIES_ELLIPSIS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Remove from Oillamp - GUI…";
                    case GERMAN -> "Aus Oillamp - GUI entfernen…";
                    case SPANISH -> "Quitar de Oillamp - GUI…";
                    case JAPANESE -> "Oillamp - GUI から外す…";
                    case CHINESE -> "从 Oillamp - GUI 中移除…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove from Genies…";
                case GERMAN -> "Aus Genies entfernen…";
                case SPANISH -> "Quitar de Genies…";
                case JAPANESE -> "Genies から外す…";
                case CHINESE -> "从 Genies 中移除…";
            };
        }

        public String DELETE_GENIE_ELLIPSIS(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete " + name + "…";
                case GERMAN -> name + " löschen…";
                case SPANISH -> "Eliminar a " + name + "…";
                case JAPANESE -> name + " を削除…";
                case CHINESE -> "删除 " + name + "…";
            };
        }

        public String DOING_A_SCHEDULED_JOB() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "running a scheduled job";
                    case GERMAN -> "führt einen geplanten Auftrag aus";
                    case SPANISH -> "ejecutando una tarea programada";
                    case JAPANESE -> "スケジュールされたジョブを実行中";
                    case CHINESE -> "正在执行计划任务";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "doing a scheduled job";
                case GERMAN -> "erledigt einen geplanten Auftrag";
                case SPANISH -> "está haciendo una tarea programada";
                case JAPANESE -> "スケジュールされたジョブを実行中";
                case CHINESE -> "正在执行计划任务";
            };
        }

        public String A_CONVERSATION_IN_WHICH_NOTHING_WAS_ASKED_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New conversation";
                case GERMAN -> "Neues Gespräch";
                case SPANISH -> "Nueva conversación";
                case JAPANESE -> "新しい会話";
                case CHINESE -> "新对话";
            };
        }
    }

    /// The words of the header above a genie's pages, and of what its lamp asks the user to allow
    /// under it.
    public record Header(Lang lang) {
        public String SOMETHING_WENT_WRONG_IN_GENIES_NOT_ONLY_IN_THIS_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Something went wrong in Oillamp - GUI, not only in this sandbox. Click to see what happened";
                    case GERMAN -> "In Oillamp - GUI ist etwas schiefgelaufen, nicht nur bei dieser Sandbox. Klicken, um zu sehen, was passiert ist";
                    case SPANISH -> "Algo salió mal en Oillamp - GUI, no solo en este sandbox. Haz clic para ver qué pasó";
                    case JAPANESE -> "このサンドボックスに限らず、Oillamp - GUI で問題が発生しました。クリックすると何が起きたかを表示します";
                    case CHINESE -> "Oillamp - GUI 出了问题，不只是这个沙箱。点击查看发生了什么";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Something went wrong in Genies, not only in this genie. Click to see what happened";
                case GERMAN -> "In Genies ist etwas schiefgelaufen, nicht nur bei diesem Dschinn. Klicken, um zu sehen, was passiert ist";
                case SPANISH -> "Algo salió mal en Genies, no solo en este genio. Haz clic para ver qué pasó";
                case JAPANESE -> "このジーニーに限らず、Genies で問題が発生しました。クリックすると何が起きたかを表示します";
                case CHINESE -> "Genies 出了问题，不只是这个精灵。点击查看发生了什么";
            };
        }

        public String DOUBLE_CLICK_TO_RENAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Double-click to rename";
                case GERMAN -> "Doppelklicken zum Umbenennen";
                case SPANISH -> "Doble clic para cambiar el nombre";
                case JAPANESE -> "ダブルクリックで名前を変更";
                case CHINESE -> "双击以重命名";
            };
        }

        public String TOKENS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count == 0 ? "" : String.format("%,d tokens", count);
                case GERMAN -> count == 0 ? "" : String.format(Locale.GERMAN, "%,d Tokens", count);
                case SPANISH -> count == 0 ? "" : String.format(Locale.of("es"), "%,d tokens", count);
                case JAPANESE -> count == 0 ? "" : String.format(Locale.JAPANESE, "%,d トークン", count);
                case CHINESE -> count == 0 ? "" : String.format(Locale.CHINESE, "%,d 个 token", count);
            };
        }

        public String TOKENS_THE_MODEL_COUNTED_FOR_THIS_GENIE_SINCE_GENIES_STARTED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Tokens the model counted for this sandbox since Oillamp - GUI started";
                    case GERMAN -> "Tokens, die das Modell für diese Sandbox gezählt hat, seit Oillamp - GUI läuft";
                    case SPANISH -> "Tokens que el modelo ha contado para este sandbox desde que se abrió Oillamp - GUI";
                    case JAPANESE -> "Oillamp - GUI の起動後に、モデルがこのサンドボックスについて数えたトークン数";
                    case CHINESE -> "自 Oillamp - GUI 启动以来，模型为此沙箱统计的 token 数";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Tokens the model counted for this genie since Genies started";
                case GERMAN -> "Tokens, die das Modell für diesen Dschinn gezählt hat, seit Genies läuft";
                case SPANISH -> "Tokens que el modelo ha contado para este genio desde que se abrió Genies";
                case JAPANESE -> "Genies の起動後に、モデルがこのジーニーについて数えたトークン数";
                case CHINESE -> "自 Genies 启动以来，模型为此精灵统计的 token 数";
            };
        }

        public String DESKTOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Desktop";
                case GERMAN -> "Desktop";
                case SPANISH -> "Escritorio";
                case JAPANESE -> "デスクトップ";
                case CHINESE -> "桌面";
            };
        }

        public String DESKTOP_WATCH_THE_GENIES_DESKTOP_AND_USE_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Desktop: view and control the sandbox's desktop";
                    case GERMAN -> "Desktop: den Desktop der Sandbox ansehen und bedienen";
                    case SPANISH -> "Escritorio: ver el escritorio del sandbox y usarlo";
                    case JAPANESE -> "デスクトップ：サンドボックスのデスクトップを表示して操作します";
                    case CHINESE -> "桌面：查看并操作沙箱的桌面";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Desktop: watch the genie's desktop, and use it";
                case GERMAN -> "Desktop: dem Dschinn auf den Desktop schauen und ihn mitbenutzen";
                case SPANISH -> "Escritorio: mira el escritorio del genio y úsalo";
                case JAPANESE -> "デスクトップ：ジーニーのデスクトップを見たり、操作したりできます";
                case CHINESE -> "桌面：查看并使用精灵的桌面";
            };
        }

        public String STOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stop";
                case GERMAN -> "Anhalten";
                case SPANISH -> "Detener";
                case JAPANESE -> "停止";
                case CHINESE -> "停止";
            };
        }

        public String STOP_WHAT_THE_GENIE_IS_DOING() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Cancel the current run";
                    case GERMAN -> "Den aktuellen Lauf abbrechen";
                    case SPANISH -> "Cancelar la ejecución actual";
                    case JAPANESE -> "現在の実行をキャンセル";
                    case CHINESE -> "取消当前运行";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Stop what the genie is doing";
                case GERMAN -> "Anhalten, was der Dschinn gerade tut";
                case SPANISH -> "Detener lo que está haciendo el genio";
                case JAPANESE -> "ジーニーが今していることを止めます";
                case CHINESE -> "停止精灵正在做的事";
            };
        }

        public String SLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop sandbox";
                    case GERMAN -> "Sandbox stoppen";
                    case SPANISH -> "Detener sandbox";
                    case JAPANESE -> "サンドボックスを停止";
                    case CHINESE -> "停止沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Sleep";
                case GERMAN -> "Schlafen legen";
                case SPANISH -> "Dormir";
                case JAPANESE -> "眠らせる";
                case CHINESE -> "休眠";
            };
        }

        public String SLEEP_END_THE_GENIES_SANDBOX() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop sandbox: end the sandbox. Its home directory and this conversation are kept.";
                    case GERMAN -> "Sandbox stoppen: die Sandbox beenden. Ihr Home-Verzeichnis und dieses Gespräch bleiben erhalten.";
                    case SPANISH -> "Detener sandbox: detiene el sandbox. Su directorio home y esta conversación se conservan.";
                    case JAPANESE -> "サンドボックスを停止：サンドボックスを終了します。ホームディレクトリとこの会話は残ります。";
                    case CHINESE -> "停止沙箱：结束沙箱。它的主目录和此对话都会保留。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Sleep: end the genie's sandbox. Its home and this conversation are kept.";
                case GERMAN -> "Schlafen legen: die Sandbox des Dschinns beenden. Sein Zuhause und dieses Gespräch bleiben erhalten.";
                case SPANISH -> "Dormir: cierra el sandbox del genio. Su hogar y esta conversación se conservan.";
                case JAPANESE -> "眠らせる：ジーニーのサンドボックスを終了します。ホームとこの会話は残ります。";
                case CHINESE -> "休眠：结束精灵的沙箱。它的主目录和此对话都会保留。";
            };
        }

        public String ASKS_YOU_TO_ALLOW(String who, String what) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> who + " requests permission: " + what;
                    case GERMAN -> who + " fordert eine Berechtigung an: " + what;
                    case SPANISH -> who + " solicita permiso para: " + what;
                    case JAPANESE -> who + " が許可を求めています：" + what;
                    case CHINESE -> who + " 请求许可：" + what;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> who + " asks you to allow: " + what;
                case GERMAN -> who + " bittet dich um Erlaubnis: " + what;
                case SPANISH -> who + " te pide permiso para: " + what;
                case JAPANESE -> who + " が許可を求めています：" + what;
                case CHINESE -> who + " 请求你允许：" + what;
            };
        }

        public String A_MODEL_ALLOWED_IT_ALREADY_THIS_ONE_NEEDS_YOU_TOO() {
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "A model allowed it already; this one needs you too. "
                    + "Nothing happens until you decide, and after a minute it is refused.";
                case GERMAN -> "Ein Modell hat es schon erlaubt, aber hier zählt auch deine Zustimmung. Bis du entscheidest, passiert nichts, und nach einer Minute wird es abgelehnt.";
                case SPANISH -> "Un modelo ya lo ha permitido, pero esto también necesita tu aprobación. No pasa nada hasta que decidas, y al cabo de un minuto se rechaza.";
                case JAPANESE -> "モデルはすでに許可しましたが、これにはあなたの許可も必要です。決めるまでは何も起こらず、1 分たつと拒否されます。";
                case CHINESE -> "模型已经允许了，但这一项还需要你同意。在你决定之前什么都不会发生，一分钟后将自动拒绝。";
            };
        }

        public String REFUSE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refuse";
                case GERMAN -> "Ablehnen";
                case SPANISH -> "Rechazar";
                case JAPANESE -> "拒否";
                case CHINESE -> "拒绝";
            };
        }

        public String ALLOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Allow";
                case GERMAN -> "Erlauben";
                case SPANISH -> "Permitir";
                case JAPANESE -> "許可";
                case CHINESE -> "允许";
            };
        }
        public String ASKS_TO_PUBLISH_THE_WEB_SERVER_IT_STARTED_ON_PORT(String who, int port) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> who + " started a web server on port " + port + " and requests publishing it to your browser";
                    case GERMAN -> who + " hat auf Port " + port + " einen Webserver gestartet und bittet darum, ihn für deinen Browser freizugeben";
                    case SPANISH -> who + " ha iniciado un servidor web en el puerto " + port + " y pide publicarlo para tu navegador";
                    case JAPANESE -> who + " がポート " + port + " で Web サーバーを起動し、ブラウザーに公開する許可を求めています";
                    case CHINESE -> who + " 在端口 " + port + " 上启动了一个网页服务器，请求将它发布给你的浏览器";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> who + " started a web server on port " + port + " and asks to publish it to your browser";
                case GERMAN -> who + " hat auf Port " + port + " einen Webserver gestartet und bittet darum, ihn für deinen Browser freizugeben";
                case SPANISH -> who + " ha iniciado un servidor web en el puerto " + port + " y pide publicarlo para tu navegador";
                case JAPANESE -> who + " がポート " + port + " で Web サーバーを起動し、ブラウザーに公開する許可を求めています";
                case CHINESE -> who + " 在端口 " + port + " 上启动了一个网页服务器，请求将它发布给你的浏览器";
            };
        }
        public String ALLOW_GIVES_IT_A_LINK_ONLY_THIS_COMPUTERS_BROWSER_CAN_OPEN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Allow gives it a link that only your browser on this computer can open, while the sandbox is running. No answer within a minute counts as no.";
                    case GERMAN -> "Mit Erlauben bekommt er einen Link, den nur dein Browser auf diesem Rechner öffnen kann, solange die Sandbox läuft. Kommt binnen einer Minute keine Antwort, gilt das als Nein.";
                    case SPANISH -> "Con Permitir recibe un enlace que solo el navegador de este equipo puede abrir, mientras el sandbox esté en marcha. Si no respondes en un minuto, cuenta como un no.";
                    case JAPANESE -> "「許可」を選ぶと、サンドボックスが起動している間だけ、このコンピューターのブラウザーでのみ開けるリンクができます。1 分以内に答えがなければ「いいえ」として扱われます。";
                    case CHINESE -> "选择“允许”后，它会得到一个只有这台电脑上的浏览器才能打开的链接，且仅在沙箱运行期间有效。一分钟内没有回答就算作拒绝。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Allow gives it a link that only your browser on this computer can open, while the genie is awake. No answer within a minute counts as no.";
                case GERMAN -> "Mit Erlauben bekommt er einen Link, den nur dein Browser auf diesem Rechner öffnen kann, solange der Dschinn wach ist. Kommt binnen einer Minute keine Antwort, gilt das als Nein.";
                case SPANISH -> "Con Permitir recibe un enlace que solo el navegador de este equipo puede abrir, mientras el genio esté despierto. Si no respondes en un minuto, cuenta como un no.";
                case JAPANESE -> "「許可」を選ぶと、ジーニーが起きている間だけ、このコンピューターのブラウザーでのみ開けるリンクができます。1 分以内に答えがなければ「いいえ」として扱われます。";
                case CHINESE -> "选择“允许”后，它会得到一个只有这台电脑上的浏览器才能打开的链接，且仅在精灵醒着时有效。一分钟内没有回答就算作拒绝。";
            };
        }
        public String LISTENS_ON_A_PORT_YOUR_BROWSER_CAN_NOW_REACH(String who, int port, String link) {
            return switch (lang.spoken()) {
                case ENGLISH -> who + " listens on port " + port + " in its sandbox, which your browser can now reach: " + link;
                case GERMAN -> who + " lauscht in seiner Sandbox auf Port " + port + ", den dein Browser jetzt erreichen kann: " + link;
                case SPANISH -> who + " escucha en el puerto " + port + " de su sandbox, al que tu navegador ya puede llegar: " + link;
                case JAPANESE -> who + " がサンドボックスのポート " + port + " で待ち受けています。ブラウザーからそのポートに届くようになりました：" + link;
                case CHINESE -> who + " 正在其沙箱的端口 " + port + " 上监听，你的浏览器现在可以访问该端口：" + link;
            };
        }
        public String THE_LINK_IS_AN_OPENING_INTO_THE_SANDBOX() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The link is an opening into the sandbox, for the browser on this computer only, while the sandbox is running. Whatever listens on that port answers; neither Oillamp - GUI nor the lamp knows what that is.";
                    case GERMAN -> "Der Link ist eine Öffnung in die Sandbox, nur für den Browser auf diesem Rechner und nur, solange die Sandbox läuft. Es antwortet, was auf diesem Port lauscht; weder Oillamp - GUI noch die Lampe weiß, was das ist.";
                    case SPANISH -> "El enlace es una abertura hacia el sandbox, solo para el navegador de este equipo y mientras el sandbox esté en marcha. Responde lo que escuche en ese puerto; ni Oillamp - GUI ni la lámpara saben qué es.";
                    case JAPANESE -> "このリンクはサンドボックスへの入り口で、サンドボックスが起動している間、このコンピューターのブラウザーからだけ開けます。応答するのはそのポートで待ち受けているものですが、それが何かは Oillamp - GUI にもランプにも分かりません。";
                    case CHINESE -> "这个链接是通往沙箱的一个入口，仅在沙箱运行期间、仅供这台电脑上的浏览器使用。应答的是在该端口上监听的程序；Oillamp - GUI 和灯都不知道那是什么。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The link is an opening into the genie's sandbox, for the browser on this computer only, while the genie is awake. Whatever listens on that port answers; neither Genies nor the lamp knows what that is.";
                case GERMAN -> "Der Link ist eine Öffnung in die Sandbox des Dschinns, nur für den Browser auf diesem Rechner und nur, solange der Dschinn wach ist. Es antwortet, was auf diesem Port lauscht; weder Genies noch die Lampe weiß, was das ist.";
                case SPANISH -> "El enlace es una abertura hacia el sandbox del genio, solo para el navegador de este equipo y mientras el genio esté despierto. Responde lo que escuche en ese puerto; ni Genies ni la lámpara saben qué es.";
                case JAPANESE -> "このリンクはジーニーのサンドボックスへの入り口で、ジーニーが起きている間、このコンピューターのブラウザーからだけ開けます。応答するのはそのポートで待ち受けているものですが、それが何かは Genies にもランプにも分かりません。";
                case CHINESE -> "这个链接是通往精灵沙箱的一个入口，仅在精灵醒着时、仅供这台电脑上的浏览器使用。应答的是在该端口上监听的程序；Genies 和神灯都不知道那是什么。";
            };
        }
        public String OPEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Open";
                case GERMAN -> "Öffnen";
                case SPANISH -> "Abrir";
                case JAPANESE -> "開く";
                case CHINESE -> "打开";
            };
        }
        public String OPEN_IT_IN_YOUR_BROWSER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Open it in your browser";
                case GERMAN -> "Im Browser öffnen";
                case SPANISH -> "Abrirlo en tu navegador";
                case JAPANESE -> "ブラウザーで開きます";
                case CHINESE -> "在浏览器中打开";
            };
        }
        public String DISMISS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Dismiss";
                case GERMAN -> "Ausblenden";
                case SPANISH -> "Descartar";
                case JAPANESE -> "閉じる";
                case CHINESE -> "关闭";
            };
        }

        public String MANAGE_THE_GENIES_ACTIONS_SCHEDULE_HISTORY_AND_HOST_ACCESS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Manage: the sandbox's actions, schedule, history and host access";
                    case GERMAN -> "Verwalten: Aktionen, Zeitplan, Verlauf und Rechnerzugriff der Sandbox";
                    case SPANISH -> "Gestionar: las acciones, la programación, el historial y el acceso al equipo del sandbox";
                    case JAPANESE -> "管理：サンドボックスの操作、スケジュール、履歴、ホストへのアクセス";
                    case CHINESE -> "管理：沙箱的操作、计划、历史和主机访问";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Manage: the genie's actions, schedule, history and host access";
                case GERMAN -> "Verwalten: Aktionen, Zeitplan, Verlauf und Rechnerzugriff des Dschinns";
                case SPANISH -> "Gestionar: las acciones, la programación, el historial y el acceso al equipo del genio";
                case JAPANESE -> "管理：ジーニーの操作、スケジュール、履歴、ホストへのアクセス";
                case CHINESE -> "管理：精灵的操作、计划、历史和主机访问";
            };
        }

        public String CHAT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Chat";
                case GERMAN -> "Chat";
                case SPANISH -> "Chat";
                case JAPANESE -> "チャット";
                case CHINESE -> "聊天";
            };
        }

        public String ACTIONS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Actions";
                case GERMAN -> "Aktionen";
                case SPANISH -> "Acciones";
                case JAPANESE -> "操作";
                case CHINESE -> "操作";
            };
        }

        public String SCHEDULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Schedule";
                case GERMAN -> "Zeitplan";
                case SPANISH -> "Programación";
                case JAPANESE -> "スケジュール";
                case CHINESE -> "计划";
            };
        }

        public String HISTORY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "History";
                case GERMAN -> "Verlauf";
                case SPANISH -> "Historial";
                case JAPANESE -> "履歴";
                case CHINESE -> "历史";
            };
        }

        public String ACCESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Access";
                case GERMAN -> "Zugriff";
                case SPANISH -> "Acceso";
                case JAPANESE -> "アクセス";
                case CHINESE -> "访问";
            };
        }

        public String CHAT_TALK_WITH_THE_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Chat: talk to the agent";
                    case GERMAN -> "Chat: mit dem Agenten reden";
                    case SPANISH -> "Chat: habla con el agente";
                    case JAPANESE -> "チャット：エージェントと話す";
                    case CHINESE -> "聊天：与智能体对话";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Chat: talk with the genie";
                case GERMAN -> "Chat: mit dem Dschinn reden";
                case SPANISH -> "Chat: habla con el genio";
                case JAPANESE -> "チャット：ジーニーと話す";
                case CHINESE -> "聊天：与精灵交谈";
            };
        }

        public String ACTIONS_RENAME_SAVE_WAKE_OR_SLEEP_LINK_ITS_FOLDERS_OR_DELETE_THE_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Actions: rename, save, start or stop, link its folders, or delete the sandbox";
                    case GERMAN -> "Aktionen: die Sandbox umbenennen, sichern, starten oder stoppen, ihre Ordner verknüpfen oder sie löschen";
                    case SPANISH -> "Acciones: cambiar el nombre del sandbox, guardarlo, iniciarlo o detenerlo, enlazar sus carpetas o eliminarlo";
                    case JAPANESE -> "操作：サンドボックスの名前の変更、保存、起動・停止、フォルダーのリンク、削除";
                    case CHINESE -> "操作：重命名、保存、启动或停止沙箱，链接其文件夹，或删除它";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Actions: rename, save, wake or sleep, link its folders, or delete the genie";
                case GERMAN -> "Aktionen: den Dschinn umbenennen, sichern, wecken oder schlafen legen, seine Ordner verknüpfen oder ihn löschen";
                case SPANISH -> "Acciones: cambiar el nombre del genio, guardarlo, despertarlo o dormirlo, enlazar sus carpetas o eliminarlo";
                case JAPANESE -> "操作：ジーニーの名前の変更、保存、起こす・眠らせる、フォルダーのリンク、削除";
                case CHINESE -> "操作：重命名、保存、唤醒或休眠精灵，链接其文件夹，或删除它";
            };
        }

        public String SCHEDULE_WHEN_JOBS_WAKE_THE_GENIE_AND_WHAT_THEY_DID() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Schedule: when jobs start the sandbox, and what they did";
                    case GERMAN -> "Zeitplan: wann Aufträge die Sandbox starten und was sie getan haben";
                    case SPANISH -> "Programación: cuándo inician las tareas el sandbox y qué hicieron";
                    case JAPANESE -> "スケジュール：ジョブがサンドボックスを起動するタイミングと、ジョブの結果";
                    case CHINESE -> "计划：任务何时启动沙箱，以及它们做了什么";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Schedule: when jobs wake the genie, and what they did";
                case GERMAN -> "Zeitplan: wann Aufträge den Dschinn wecken und was sie getan haben";
                case SPANISH -> "Programación: cuándo despiertan las tareas al genio y qué hicieron";
                case JAPANESE -> "スケジュール：ジョブがジーニーを起こすタイミングと、ジョブの結果";
                case CHINESE -> "计划：任务何时唤醒精灵，以及它们做了什么";
            };
        }

        public String HISTORY_THE_MOMENTS_THE_GENIES_HOME_WAS_SAVED_AT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "History: the snapshots of the sandbox's home directory, and going back to one";
                    case GERMAN -> "Verlauf: die Snapshots des Home-Verzeichnisses der Sandbox, und zu einem davon zurückkehren";
                    case SPANISH -> "Historial: las instantáneas del directorio home del sandbox, y volver a una de ellas";
                    case JAPANESE -> "履歴：サンドボックスのホームディレクトリのスナップショットと、その時点に戻ること";
                    case CHINESE -> "历史：沙箱主目录的各个快照，以及回到其中之一";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "History: the moments the genie's home was saved at, and going back to one";
                case GERMAN -> "Verlauf: die gesicherten Stände des Dschinns, und zu einem davon zurückkehren";
                case SPANISH -> "Historial: los momentos en que se guardó el hogar del genio, y volver a uno de ellos";
                case JAPANESE -> "履歴：ジーニーのホームを保存した時点と、その時点に戻ること";
                case CHINESE -> "历史：精灵主目录的各个保存点，以及回到其中之一";
            };
        }

        public String HOST_ACCESS_WHETHER_THE_GENIE_MAY_REACH_THIS_COMPUTER() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Host access: whether the sandbox may reach this computer, and its rules";
                    case GERMAN -> "Rechnerzugriff: ob die Sandbox auf diesen Rechner zugreifen darf, und nach welchen Regeln";
                    case SPANISH -> "Acceso al equipo: si el sandbox puede acceder a este equipo, y con qué reglas";
                    case JAPANESE -> "ホストへのアクセス：サンドボックスがこのコンピューターにアクセスできるかどうかと、そのルール";
                    case CHINESE -> "主机访问：沙箱能否访问这台电脑，以及相关规则";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Host access: whether the genie may reach this computer, and its rules";
                case GERMAN -> "Rechnerzugriff: ob der Dschinn auf diesen Rechner zugreifen darf, und nach welchen Regeln";
                case SPANISH -> "Acceso al equipo: si el genio puede acceder a este equipo, y con qué reglas";
                case JAPANESE -> "ホストへのアクセス：ジーニーがこのコンピューターにアクセスできるかどうかと、そのルール";
                case CHINESE -> "主机访问：精灵能否访问这台电脑，以及相关规则";
            };
        }

        public String NOTIFICATIONS_WHAT_THE_GENIES_LAMP_ASKED_AND_TOLD_YOU() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Notifications: what the sandbox's lamp asked and told you";
                    case GERMAN -> "Benachrichtigungen: was die Lampe der Sandbox dich gefragt und dir gesagt hat";
                    case SPANISH -> "Notificaciones: lo que la lámpara del sandbox te preguntó y te contó";
                    case JAPANESE -> "通知：サンドボックスのランプが尋ねたこと、伝えたこと";
                    case CHINESE -> "通知：沙箱的灯问过你和告诉过你的事";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Notifications: what the genie's lamp asked and told you";
                case GERMAN -> "Benachrichtigungen: was die Lampe des Dschinns dich gefragt und dir gesagt hat";
                case SPANISH -> "Notificaciones: lo que la lámpara del genio te preguntó y te contó";
                case JAPANESE -> "通知: ジーニーのランプが尋ねたこと、伝えたこと";
                case CHINESE -> "通知：精灵的灯问过你和告诉过你的事";
            };
        }

        public String NOTIFICATIONS_SOMETHING_NEW_NEEDS_A_LOOK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Notifications: something new needs a look";
                case GERMAN -> "Benachrichtigungen: etwas Neues will angesehen werden";
                case SPANISH -> "Notificaciones: hay algo nuevo que mirar";
                case JAPANESE -> "通知: 新しく確認が必要なものがあります";
                case CHINESE -> "通知：有新内容需要查看";
            };
        }

        public String BACK_FROM_THE_NOTIFICATIONS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Back to where you were";
                case GERMAN -> "Zurück dorthin, wo du warst";
                case SPANISH -> "Volver a donde estabas";
                case JAPANESE -> "元の画面に戻る";
                case CHINESE -> "回到之前的页面";
            };
        }
    }

    /// The words of a genie's desktop, beside its chat, and of how it is shown.
    public record Desktop(Lang lang) {
        public String DRAG_TO_SHARE_THE_ROOM_BETWEEN_THE_CHAT_AND_THE_DESKTOP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH ->
                        "Drag to share the room between the chat and the desktop, or all the way to close the desktop."
                        + " Double-click to let Oillamp - GUI share it";
                    case GERMAN -> "Ziehen, um den Platz zwischen Chat und Desktop aufzuteilen, oder ganz zur Seite, um den Desktop zu schließen. Doppelklicken, damit Oillamp - GUI ihn aufteilt";
                    case SPANISH -> "Arrastra para repartir el espacio entre el chat y el escritorio, o hasta el borde para cerrar el escritorio. Doble clic para que Oillamp - GUI lo reparta";
                    case JAPANESE -> "ドラッグしてチャットとデスクトップの幅を分けます。端までドラッグするとデスクトップを閉じます。ダブルクリックすると Oillamp - GUI が調整します";
                    case CHINESE -> "拖动以分配聊天与桌面的空间，拖到尽头可关闭桌面。双击则由 Oillamp - GUI 自动分配";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Drag to share the room between the chat and the desktop, or all the way to close the desktop."
                    + " Double-click to let Genies share it";
                case GERMAN -> "Ziehen, um den Platz zwischen Chat und Desktop aufzuteilen, oder ganz zur Seite, um den Desktop zu schließen. Doppelklicken, damit Genies ihn aufteilt";
                case SPANISH -> "Arrastra para repartir el espacio entre el chat y el escritorio, o hasta el borde para cerrar el escritorio. Doble clic para que Genies lo reparta";
                case JAPANESE -> "ドラッグしてチャットとデスクトップの幅を分けます。端までドラッグするとデスクトップを閉じます。ダブルクリックすると Genies が調整します";
                case CHINESE -> "拖动以分配聊天与桌面的空间，拖到尽头可关闭桌面。双击则由 Genies 自动分配";
            };
        }

        public String FITTED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "fitted";
                case GERMAN -> "eingepasst";
                case SPANISH -> "ajustado";
                case JAPANESE -> "フィット";
                case CHINESE -> "已适配";
            };
        }

        public String RECORDED_SO_IT_KEEPS_ITS_OWN_SIZE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Recorded, so it keeps its own size";
                case GERMAN -> "Wird aufgezeichnet und behält deshalb seine eigene Größe";
                case SPANISH -> "Se está grabando, así que conserva su propio tamaño";
                case JAPANESE -> "録画中のため、元のサイズのままです";
                case CHINESE -> "正在录制，因此保持原有尺寸";
            };
        }

        public String CLICK_THE_DESKTOP_TO_USE_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click the desktop to use it";
                case GERMAN -> "Klicke auf den Desktop, um ihn zu benutzen";
                case SPANISH -> "Haz clic en el escritorio para usarlo";
                case JAPANESE -> "クリックするとデスクトップを操作できます";
                case CHINESE -> "点击桌面即可使用";
            };
        }

        public String SHOWS_YOU(String who, String what) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> who + " shows: " + what;
                    case GERMAN -> who + " zeigt: " + what;
                    case SPANISH -> who + " muestra: " + what;
                    case JAPANESE -> who + " が表示中：" + what;
                    case CHINESE -> who + " 正在显示：" + what;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> who + " shows you: " + what;
                case GERMAN -> who + " zeigt dir: " + what;
                case SPANISH -> who + " te muestra: " + what;
                case JAPANESE -> who + " が表示中：" + what;
                case CHINESE -> who + " 正在展示：" + what;
            };
        }

        public String FIT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Fit";
                case GERMAN -> "Einpassen";
                case SPANISH -> "Ajustar";
                case JAPANESE -> "フィット";
                case CHINESE -> "适配";
            };
        }

        public String GIVE_THE_DESKTOP_THE_SIZE_OF_THIS_PANEL() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Give the desktop the size of this panel, so what the agent shows fills it. It gets its own size back when you close it.";
                    case GERMAN -> "Dem Desktop die Größe dieses Bereichs geben, damit das, was der Agent zeigt, ihn ausfüllt. Beim Schließen bekommt er seine eigene Größe zurück.";
                    case SPANISH -> "Da al escritorio el tamaño de este panel, para que lo que muestra el agente lo llene. Recupera su tamaño cuando lo cierras.";
                    case JAPANESE -> "デスクトップをこのパネルの大きさにして、エージェントの表示でパネルを満たします。閉じると元の大きさに戻ります。";
                    case CHINESE -> "让桌面采用此面板的大小，使智能体展示的内容填满面板。关闭后会恢复原有大小。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Give the desktop the size of this panel, so what the genie shows fills it."
                    + " It gets its own size back when you close it.";
                case GERMAN -> "Dem Desktop die Größe dieses Bereichs geben, damit das, was der Dschinn zeigt, ihn ausfüllt. Beim Schließen bekommt er seine eigene Größe zurück.";
                case SPANISH -> "Da al escritorio el tamaño de este panel, para que lo que muestra el genio lo llene. Recupera su tamaño cuando lo cierras.";
                case JAPANESE -> "デスクトップをこのパネルの大きさにして、ジーニーの表示でパネルを満たします。閉じると元の大きさに戻ります。";
                case CHINESE -> "让桌面采用此面板的大小，使精灵展示的内容填满面板。关闭后会恢复原有大小。";
            };
        }

        public String FIXED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Fixed";
                case GERMAN -> "Fest";
                case SPANISH -> "Fijo";
                case JAPANESE -> "固定";
                case CHINESE -> "固定";
            };
        }

        public String SHOW_THE_WHOLE_DESKTOP_AT_ITS_OWN_SIZE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Show the whole desktop at its own size, shrunk into this panel";
                case GERMAN -> "Den ganzen Desktop in seiner eigenen Größe zeigen, verkleinert auf diesen Bereich";
                case SPANISH -> "Mostrar el escritorio entero a su propio tamaño, reducido para que quepa en este panel";
                case JAPANESE -> "デスクトップ全体を元の大きさのまま、このパネルに縮小して表示します";
                case CHINESE -> "按原有尺寸显示整个桌面，并缩放到此面板中";
            };
        }

        public String SMALLER_OR_CTRL_AND_THE_MOUSE_WHEEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Smaller (or Ctrl and the mouse wheel on the desktop)";
                case GERMAN -> "Kleiner (oder Strg und Mausrad auf dem Desktop)";
                case SPANISH -> "Más pequeño (o Ctrl y la rueda del ratón sobre el escritorio)";
                case JAPANESE -> "縮小（デスクトップ上で Ctrl ＋ マウスホイールでも可）";
                case CHINESE -> "缩小（也可在桌面上按住 Ctrl 并滚动鼠标滚轮）";
            };
        }

        public String LARGER_OR_CTRL_AND_THE_MOUSE_WHEEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Larger (or Ctrl and the mouse wheel on the desktop)";
                case GERMAN -> "Größer (oder Strg und Mausrad auf dem Desktop)";
                case SPANISH -> "Más grande (o Ctrl y la rueda del ratón sobre el escritorio)";
                case JAPANESE -> "拡大（デスクトップ上で Ctrl ＋ マウスホイールでも可）";
                case CHINESE -> "放大（也可在桌面上按住 Ctrl 并滚动鼠标滚轮）";
            };
        }

        public String KEYS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Keys";
                case GERMAN -> "Tasten";
                case SPANISH -> "Teclas";
                case JAPANESE -> "キー";
                case CHINESE -> "快捷键";
            };
        }

        public String THE_KEYS_THAT_MAKE_A_WINDOW_ON_THE_DESKTOP_FULLSCREEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The keys that make a window on the desktop fullscreen, close it or minimize it";
                case GERMAN -> "Die Tasten, mit denen du ein Fenster auf dem Desktop als Vollbild zeigst, schließt oder minimierst";
                case SPANISH -> "Las teclas que ponen una ventana del escritorio a pantalla completa, la cierran o la minimizan";
                case JAPANESE -> "デスクトップ上のウィンドウを全画面表示にする、閉じる、最小化するためのキー";
                case CHINESE -> "用于将桌面上的窗口全屏、关闭或最小化的快捷键";
            };
        }

        public String KEYS_FOR_THE_DESKTOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Keys for the desktop";
                case GERMAN -> "Tasten für den Desktop";
                case SPANISH -> "Teclas del escritorio";
                case JAPANESE -> "デスクトップのキー操作";
                case CHINESE -> "桌面快捷键";
            };
        }

        public String CLICK_A_WINDOW_FIRST_SO_THAT_IT_HAS_THE_KEYBOARD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click a window first, so that it has the keyboard.";
                case GERMAN -> "Klicke zuerst auf ein Fenster, damit die Tasten dort ankommen.";
                case SPANISH -> "Primero haz clic en una ventana, para que reciba el teclado.";
                case JAPANESE -> "先にウィンドウをクリックして、キー入力がそのウィンドウに届くようにしてください。";
                case CHINESE -> "请先点击一个窗口，让它获得键盘焦点。";
            };
        }

        public String FULLSCREEN_AND_BACK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Fullscreen, and back";
                case GERMAN -> "Vollbild und zurück";
                case SPANISH -> "Pantalla completa, y volver";
                case JAPANESE -> "全画面表示と解除";
                case CHINESE -> "全屏 / 退出全屏";
            };
        }

        public String CLOSE_THE_WINDOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Close the window";
                case GERMAN -> "Fenster schließen";
                case SPANISH -> "Cerrar la ventana";
                case JAPANESE -> "ウィンドウを閉じる";
                case CHINESE -> "关闭窗口";
            };
        }

        public String MINIMIZE_THE_WINDOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Minimize the window";
                case GERMAN -> "Fenster minimieren";
                case SPANISH -> "Minimizar la ventana";
                case JAPANESE -> "ウィンドウを最小化";
                case CHINESE -> "最小化窗口";
            };
        }

        public String BRING_EVERY_MINIMIZED_WINDOW_BACK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Bring every minimized window back";
                case GERMAN -> "Alle minimierten Fenster zurückholen";
                case SPANISH -> "Recuperar todas las ventanas minimizadas";
                case JAPANESE -> "最小化したウィンドウをすべて元に戻す";
                case CHINESE -> "恢复所有最小化的窗口";
            };
        }

        public String SUPER_IS_THE_KEY_WITH_THE_WINDOWS_LOGO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Super is the key with the Windows logo.";
                case GERMAN -> "Super ist die Taste mit dem Windows-Logo.";
                case SPANISH -> "Super es la tecla con el logotipo de Windows.";
                case JAPANESE -> "Super は Windows ロゴのキーです。";
                case CHINESE -> "Super 键就是印有 Windows 徽标的键。";
            };
        }

        public String CTRL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ctrl";
                case GERMAN -> "Strg";
                case SPANISH -> "Ctrl";
                case JAPANESE -> "Ctrl";
                case CHINESE -> "Ctrl";
            };
        }

        public String SUPER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Super";
                case GERMAN -> "Super";
                case SPANISH -> "Super";
                case JAPANESE -> "Super";
                case CHINESE -> "Super";
            };
        }

        public String THE_DESKTOP_SHOWS_HERE_WHILE_THE_GENIE_IS_AWAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The desktop shows here while the sandbox is running.";
                    case GERMAN -> "Solange die Sandbox läuft, erscheint hier ihr Desktop.";
                    case SPANISH -> "El escritorio aparece aquí mientras el sandbox está en marcha.";
                    case JAPANESE -> "サンドボックスが起動している間、ここにデスクトップが表示されます。";
                    case CHINESE -> "沙箱运行期间，桌面会显示在这里。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The desktop shows here while the genie is awake.";
                case GERMAN -> "Solange der Dschinn wach ist, erscheint hier sein Desktop.";
                case SPANISH -> "El escritorio aparece aquí mientras el genio está despierto.";
                case JAPANESE -> "ジーニーが起きている間、ここにデスクトップが表示されます。";
                case CHINESE -> "精灵醒着时，桌面会显示在这里。";
            };
        }

        public String CONNECTING_TO_THE_DESKTOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Connecting to the desktop…";
                case GERMAN -> "Verbinde mit dem Desktop…";
                case SPANISH -> "Conectando con el escritorio…";
                case JAPANESE -> "デスクトップに接続中…";
                case CHINESE -> "正在连接桌面…";
            };
        }

        public String THE_DESKTOP_WENT_AWAY(String why) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The desktop went away: " + why;
                case GERMAN -> "Die Verbindung zum Desktop ist abgerissen: " + why;
                case SPANISH -> "Se perdió la conexión con el escritorio: " + why;
                case JAPANESE -> "デスクトップとの接続が切れました：" + why;
                case CHINESE -> "与桌面的连接已断开：" + why;
            };
        }

        public String COULD_NOT_SHOW_THE_DESKTOP(String why) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Could not show the desktop: " + why;
                case GERMAN -> "Der Desktop ließ sich nicht anzeigen: " + why;
                case SPANISH -> "No se pudo mostrar el escritorio: " + why;
                case JAPANESE -> "デスクトップを表示できませんでした：" + why;
                case CHINESE -> "无法显示桌面：" + why;
            };
        }
    }

    /// The words of a genie's chat: the conversation, the files the genie hands out, and the
    /// composer under it.
    public record Chat(Lang lang) {
        public String BYTES(long count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count + " bytes";
                case GERMAN -> count + " Bytes";
                case SPANISH -> count + " bytes";
                case JAPANESE -> count + " バイト";
                case CHINESE -> count + " 字节";
            };
        }

        public String HANDED_YOU_A_FILE(String size) {
            return switch (lang.spoken()) {
                case ENGLISH -> "handed you a file, " + size;
                case GERMAN -> "hat dir eine Datei gegeben, " + size;
                case SPANISH -> "te ha dado un archivo, " + size;
                case JAPANESE -> "ファイルを渡しました（" + size + "）";
                case CHINESE -> "交给你一个文件，" + size;
            };
        }

        public String YOU_GAVE_THE_GENIE_THIS_FILE_IN_INBOX() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "you gave the sandbox this file, in ~/inbox";
                    case GERMAN -> "du hast der Sandbox diese Datei gegeben, in ~/inbox";
                    case SPANISH -> "le diste este archivo al sandbox, en ~/inbox";
                    case JAPANESE -> "このファイルをサンドボックスに渡しました（~/inbox）";
                    case CHINESE -> "你把这个文件交给了沙箱，在 ~/inbox 中";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "you gave the genie this file, in ~/inbox";
                case GERMAN -> "du hast dem Dschinn diese Datei gegeben, in ~/inbox";
                case SPANISH -> "le diste este archivo al genio, en ~/inbox";
                case JAPANESE -> "このファイルをジーニーに渡しました（~/inbox）";
                case CHINESE -> "你把这个文件交给了精灵，在 ~/inbox 中";
            };
        }

        public String ONLY_FILES_CAN_BE_GIVEN_AND_IS_A_FOLDER(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Only files can be given to the sandbox, and " + name + " is a folder.";
                    case GERMAN -> "An die Sandbox können nur Dateien übergeben werden, und " + name + " ist ein Ordner.";
                    case SPANISH -> "Al sandbox solo se le pueden dar archivos, y " + name + " es una carpeta.";
                    case JAPANESE -> "サンドボックスに渡せるのはファイルだけです。" + name + " はフォルダーです。";
                    case CHINESE -> "只能把文件交给沙箱，而 " + name + " 是一个文件夹。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Only files can be given to the genie, and " + name + " is a folder.";
                case GERMAN -> "Dem Dschinn lassen sich nur Dateien geben, und " + name + " ist ein Ordner.";
                case SPANISH -> "Al genio solo se le pueden dar archivos, y " + name + " es una carpeta.";
                case JAPANESE -> "ジーニーに渡せるのはファイルだけです。" + name + " はフォルダーです。";
                case CHINESE -> "只能把文件交给精灵，而 " + name + " 是一个文件夹。";
            };
        }

        public String OILLAMP_COULD_NOT_REACH_THE_MODEL_SERVICE_AT(String host, String why) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "oillamp could not reach the model service at " + host + " (" + why + "), so the agent got no answer. The service, or this computer's route to it, is down; the sandbox is fine.";
                    case GERMAN -> "oillamp hat den Modelldienst unter " + host + " nicht erreicht (" + why + "), der Agent hat also keine Antwort bekommen. Der Dienst oder der Weg dieses Rechners dorthin ist ausgefallen; die Sandbox ist in Ordnung.";
                    case SPANISH -> "oillamp no pudo llegar al servicio de modelos en " + host + " (" + why + "), así que el agente no recibió respuesta. El servicio, o la ruta de este equipo hasta él, no funciona; el sandbox está bien.";
                    case JAPANESE -> "oillamp は " + host + " のモデルサービスに接続できませんでした（" + why + "）。そのためエージェントは回答を受け取れませんでした。サービスか、このコンピューターからの経路が止まっています。サンドボックスは正常です。";
                    case CHINESE -> "oillamp 无法连接到 " + host + " 上的模型服务（" + why + "），因此智能体没有收到回答。该服务或这台电脑通往它的网络出现了故障；沙箱本身没有问题。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not reach the model service at " + host + " (" + why + "), so the genie got no answer. "
                    + "The service, or this computer's way to it, is down; the genie is fine.";
                case GERMAN -> "oillamp hat den Modelldienst unter " + host + " nicht erreicht (" + why + "), der Dschinn hat also keine Antwort bekommen. Der Dienst oder der Weg dieses Rechners dorthin ist ausgefallen; dem Dschinn geht es gut.";
                case SPANISH -> "oillamp no pudo llegar al servicio de modelos en " + host + " (" + why + "), así que el genio no recibió respuesta. El servicio, o el camino de este equipo hasta él, no funciona; el genio está bien.";
                case JAPANESE -> "oillamp は " + host + " のモデルサービスに接続できませんでした（" + why + "）。そのためジーニーは回答を受け取れませんでした。サービスか、このコンピューターからの経路が止まっています。ジーニーは無事です。";
                case CHINESE -> "oillamp 无法连接到 " + host + " 上的模型服务（" + why + "），因此精灵没有收到回答。该服务或这台电脑通往它的网络出现了故障；精灵本身没有问题。";
            };
        }

        public String THE_CONNECTION_TO_THE_MODEL_SERVICE_BROKE_OFF_BEFORE_AN_ANSWER_CAME() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The connection to the model service broke off before an answer came, so the agent got none. The sandbox is fine.";
                    case GERMAN -> "Die Verbindung zum Modelldienst brach ab, bevor eine Antwort kam, der Agent hat also keine bekommen. Die Sandbox ist in Ordnung.";
                    case SPANISH -> "La conexión con el servicio de modelos se cortó antes de que llegara una respuesta, así que el agente no recibió ninguna. El sandbox está bien.";
                    case JAPANESE -> "回答が届く前にモデルサービスとの接続が切れたため、エージェントは回答を受け取れませんでした。サンドボックスは正常です。";
                    case CHINESE -> "在回答到达之前，与模型服务的连接中断了，因此智能体没有收到回答。沙箱本身没有问题。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The connection to the model service broke off before an answer came, so the genie got none. The genie is fine.";
                case GERMAN -> "Die Verbindung zum Modelldienst brach ab, bevor eine Antwort kam, der Dschinn hat also keine bekommen. Dem Dschinn geht es gut.";
                case SPANISH -> "La conexión con el servicio de modelos se cortó antes de que llegara una respuesta, así que el genio no recibió ninguna. El genio está bien.";
                case JAPANESE -> "回答が届く前にモデルサービスとの接続が切れたため、ジーニーは回答を受け取れませんでした。ジーニーは無事です。";
                case CHINESE -> "在回答到达之前，与模型服务的连接中断了，因此精灵没有收到回答。精灵本身没有问题。";
            };
        }

        public String THE_MODEL_SERVER_ON_THIS_COMPUTER_DOES_NOT_ANSWER() {
            String app = lang.APP_NAME();
            return switch (lang.spoken()) {
                case ENGLISH -> "The model server on this computer does not answer. If it is Ollama, " + app + " starts it again.";
                case GERMAN -> "Der Modellserver auf diesem Rechner antwortet nicht. Wenn es Ollama ist, startet " + app + " es wieder.";
                case SPANISH -> "El servidor de modelos de este equipo no responde. Si es Ollama, " + app + " lo vuelve a iniciar.";
                case JAPANESE -> "このコンピューターのモデルサーバーが応答しません。Ollama であれば、" + app + " が再起動します。";
                case CHINESE -> "这台电脑上的模型服务器没有响应。如果是 Ollama，" + app + " 会重新启动它。";
            };
        }

        public String THE_MODEL_SERVICE_REFUSED_THE_KEY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The model service refused the key";
                case GERMAN -> "Der Modelldienst hat den Schlüssel abgelehnt";
                case SPANISH -> "El servicio de modelos rechazó la clave";
                case JAPANESE -> "モデルサービスがキーを拒否しました";
                case CHINESE -> "模型服务拒绝了该密钥";
            };
        }

        public String THE_MODEL_SERVICE_TAKES_NO_MORE_REQUESTS_FOR_NOW_OR_THE_KEYS_CREDIT_RAN_OUT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The model service takes no more requests for now, or the key's credit ran out";
                case GERMAN -> "Der Modelldienst nimmt gerade keine Anfragen mehr an, oder das Guthaben des Schlüssels ist aufgebraucht";
                case SPANISH -> "El servicio de modelos no acepta más solicitudes por ahora, o se agotó el crédito de la clave";
                case JAPANESE -> "モデルサービスが今はこれ以上リクエストを受け付けないか、キーのクレジットが尽きました";
                case CHINESE -> "模型服务暂时不再接受请求，或者该密钥的额度已用完";
            };
        }

        public String THE_MODEL_SERVICE_HAD_TROUBLE_OF_ITS_OWN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The model service had trouble of its own";
                case GERMAN -> "Der Modelldienst hatte selbst Probleme";
                case SPANISH -> "El servicio de modelos tuvo problemas propios";
                case JAPANESE -> "モデルサービス側で問題が起きました";
                case CHINESE -> "模型服务自身出了问题";
            };
        }

        public String THE_MODEL_SERVICE_REFUSED_THE_REQUEST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The model service refused the request";
                case GERMAN -> "Der Modelldienst hat die Anfrage abgelehnt";
                case SPANISH -> "El servicio de modelos rechazó la solicitud";
                case JAPANESE -> "モデルサービスがリクエストを拒否しました";
                case CHINESE -> "模型服务拒绝了该请求";
            };
        }

        public String REFUSED_THE_REQUEST(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> model + " refused the request";
                case GERMAN -> model + " hat die Anfrage abgelehnt";
                case SPANISH -> model + " rechazó la solicitud";
                case JAPANESE -> model + " がリクエストを拒否しました";
                case CHINESE -> model + " 拒绝了该请求";
            };
        }

        public String WITH_STATUS(String who, int code, String said) {
            return switch (lang.spoken()) {
                case ENGLISH -> who + " (" + code + "): " + said;
                case GERMAN -> who + " (" + code + "): " + said;
                case SPANISH -> who + " (" + code + "): " + said;
                case JAPANESE -> who + "（" + code + "）：" + said;
                case CHINESE -> who + "（" + code + "）：" + said;
            };
        }

        public String THE_MODEL_COULD_NOT_ANSWER(String said) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The model could not answer: " + said;
                case GERMAN -> "Das Modell konnte nicht antworten: " + said;
                case SPANISH -> "El modelo no pudo responder: " + said;
                case JAPANESE -> "モデルが回答できませんでした：" + said;
                case CHINESE -> "模型无法回答：" + said;
            };
        }

        public String SAVED_AS_A_MOMENT_OF_THE_HISTORY(String message) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Saved as a history snapshot" + (message.isBlank() ? "" : ": " + message.strip()) + ". The history page brings the sandbox back to it.";
                    case GERMAN -> "Als Snapshot im Verlauf gespeichert" + (message.isBlank() ? "" : ": " + message.strip()) + ". Auf der Verlaufsseite bringst du die Sandbox dorthin zurück.";
                    case SPANISH -> "Guardado como instantánea del historial" + (message.isBlank() ? "" : ": " + message.strip()) + ". La página del historial devuelve el sandbox a ella.";
                    case JAPANESE -> "履歴のスナップショットとして保存しました" + (message.isBlank() ? "" : "：" + message.strip()) + "。履歴ページからサンドボックスをこの時点に戻せます。";
                    case CHINESE -> "已保存为历史记录中的一个快照" + (message.isBlank() ? "" : "：" + message.strip()) + "。可以在历史记录页面让沙箱回到这里。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved as a moment of the history" + (message.isBlank() ? "" : ": " + message.strip()) + ". The history page brings the genie back to it.";
                case GERMAN -> "Als Stand im Verlauf gespeichert" + (message.isBlank() ? "" : ": " + message.strip()) + ". Auf der Verlaufsseite bringst du den Dschinn dorthin zurück.";
                case SPANISH -> "Guardado como un momento del historial" + (message.isBlank() ? "" : ": " + message.strip()) + ". La página del historial devuelve al genio a él.";
                case JAPANESE -> "履歴の時点として保存しました" + (message.isBlank() ? "" : "：" + message.strip()) + "。履歴ページからジーニーをこの時点に戻せます。";
                case CHINESE -> "已保存为历史记录中的一个保存点" + (message.isBlank() ? "" : "：" + message.strip()) + "。可以在历史记录页面让精灵回到这里。";
            };
        }

        public String THERE_IS_NO_MODEL_KEY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "There is no model key.";
                case GERMAN -> "Es gibt keinen Modellschlüssel.";
                case SPANISH -> "No hay ninguna clave del modelo.";
                case JAPANESE -> "モデルのキーがありません。";
                case CHINESE -> "没有模型密钥。";
            };
        }

        public String THE_GENIE_COULD_NOT_BE_STOPPED(String reason) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox could not be stopped: " + reason;
                    case GERMAN -> "Die Sandbox ließ sich nicht stoppen: " + reason;
                    case SPANISH -> "No se pudo detener el sandbox: " + reason;
                    case JAPANESE -> "サンドボックスを停止できませんでした：" + reason;
                    case CHINESE -> "无法停止沙箱：" + reason;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie could not be stopped: " + reason;
                case GERMAN -> "Der Dschinn ließ sich nicht anhalten: " + reason;
                case SPANISH -> "No se pudo detener al genio: " + reason;
                case JAPANESE -> "ジーニーを止められませんでした：" + reason;
                case CHINESE -> "无法停止精灵：" + reason;
            };
        }

        public String THE_DECISION_DID_NOT_REACH_THE_GENIES_LAMP(String reason) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The decision did not reach the sandbox's lamp: " + reason;
                    case GERMAN -> "Die Entscheidung hat die Lampe der Sandbox nicht erreicht: " + reason;
                    case SPANISH -> "La decisión no llegó a la lámpara del sandbox: " + reason;
                    case JAPANESE -> "決定がサンドボックスのランプに届きませんでした：" + reason;
                    case CHINESE -> "该决定未能送达沙箱的灯：" + reason;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The decision did not reach the genie's lamp: " + reason;
                case GERMAN -> "Die Entscheidung hat die Lampe des Dschinns nicht erreicht: " + reason;
                case SPANISH -> "La decisión no llegó a la lámpara del genio: " + reason;
                case JAPANESE -> "決定がジーニーのランプに届きませんでした：" + reason;
                case CHINESE -> "该决定未能送达精灵的神灯：" + reason;
            };
        }

        public String THAT_CONVERSATION_IS_NOT_THERE_ANY_MORE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "That conversation is not there any more.";
                case GERMAN -> "Dieses Gespräch gibt es nicht mehr.";
                case SPANISH -> "Esa conversación ya no existe.";
                case JAPANESE -> "その会話はもうありません。";
                case CHINESE -> "那个对话已经不存在了。";
            };
        }

        public String THE_CONVERSATION_OF_THAT_QUESTION_IS_NOT_THERE_ANY_MORE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The conversation of that question is not there any more.";
                case GERMAN -> "Das Gespräch zu dieser Frage gibt es nicht mehr.";
                case SPANISH -> "La conversación de esa pregunta ya no existe.";
                case JAPANESE -> "その質問の会話はもうありません。";
                case CHINESE -> "那个问题所在的对话已经不存在了。";
            };
        }

        public String THE_CONVERSATION_COULD_NOT_BE_DELETED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The conversation could not be deleted: " + reason;
                case GERMAN -> "Das Gespräch ließ sich nicht löschen: " + reason;
                case SPANISH -> "No se pudo eliminar la conversación: " + reason;
                case JAPANESE -> "会話を削除できませんでした：" + reason;
                case CHINESE -> "无法删除对话：" + reason;
            };
        }

        public String THE_GENIE_IS_ASLEEP_WAKE_IT_FIRST() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox is stopped; start it first.";
                    case GERMAN -> "Die Sandbox ist gestoppt; starte sie zuerst.";
                    case SPANISH -> "El sandbox está detenido; inícialo primero.";
                    case JAPANESE -> "サンドボックスは停止しています。先に起動してください。";
                    case CHINESE -> "沙箱已停止；请先启动它。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie is asleep; wake it first.";
                case GERMAN -> "Der Dschinn schläft; weck ihn zuerst.";
                case SPANISH -> "El genio está dormido; despiértalo primero.";
                case JAPANESE -> "ジーニーは眠っています。先に起こしてください。";
                case CHINESE -> "精灵正在休眠；请先唤醒它。";
            };
        }

        public String THE_GENIE_KEEPS_ANSWERING_WITH_UNTIL_IT_WAKES_AGAIN(String model, String reason) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The agent keeps answering with " + model + " until the sandbox restarts: " + reason;
                    case GERMAN -> "Der Agent antwortet weiter mit " + model + ", bis die Sandbox neu startet: " + reason;
                    case SPANISH -> "El agente sigue respondiendo con " + model + " hasta que el sandbox se reinicie: " + reason;
                    case JAPANESE -> "エージェントはサンドボックスが再起動するまで " + model + " で答え続けます：" + reason;
                    case CHINESE -> "在沙箱重新启动之前，智能体会继续使用 " + model + " 回答：" + reason;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie keeps answering with " + model + " until it wakes again: " + reason;
                case GERMAN -> "Der Dschinn antwortet weiter mit " + model + ", bis er wieder aufwacht: " + reason;
                case SPANISH -> "El genio sigue respondiendo con " + model + " hasta que vuelva a despertar: " + reason;
                case JAPANESE -> "ジーニーは次に起きるまで " + model + " で答え続けます：" + reason;
                case CHINESE -> "在下次醒来之前，精灵会继续使用 " + model + " 回答：" + reason;
            };
        }

        public String SAVED_TO(String name, String target) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved " + name + " to " + target + ".";
                case GERMAN -> name + " unter " + target + " gespeichert.";
                case SPANISH -> name + " guardado en " + target + ".";
                case JAPANESE -> name + " を " + target + " に保存しました。";
                case CHINESE -> "已将 " + name + " 保存到 " + target + "。";
            };
        }

        public String STOPPED_BEFORE_THE_ANSWER_WAS_DONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stopped before the answer was done.";
                case GERMAN -> "Angehalten, bevor die Antwort fertig war.";
                case SPANISH -> "Detenido antes de terminar la respuesta.";
                case JAPANESE -> "回答が終わる前に止めました。";
                case CHINESE -> "在回答完成之前已停止。";
            };
        }

        public String THIS_MESSAGE_DID_NOT_REACH_THE_GENIE_SEND_IT_AGAIN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "This message did not reach the sandbox. Send it again once the problem is solved.";
                    case GERMAN -> "Diese Nachricht hat die Sandbox nicht erreicht. Schick sie noch einmal, sobald das Problem behoben ist.";
                    case SPANISH -> "Este mensaje no llegó al sandbox. Envíalo de nuevo cuando el problema esté resuelto.";
                    case JAPANESE -> "このメッセージはサンドボックスに届きませんでした。問題が解決したら、もう一度送ってください。";
                    case CHINESE -> "这条消息没有送达沙箱。问题解决后，请再发送一次。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "This message did not reach the genie. Send it again once the problem is solved.";
                case GERMAN -> "Diese Nachricht hat den Dschinn nicht erreicht. Schick sie noch einmal, sobald das Problem behoben ist.";
                case SPANISH -> "Este mensaje no llegó al genio. Envíalo de nuevo cuando el problema esté resuelto.";
                case JAPANESE -> "このメッセージはジーニーに届きませんでした。問題が解決したら、もう一度送ってください。";
                case CHINESE -> "这条消息没有送达精灵。问题解决后，请再发送一次。";
            };
        }

        public String TRYING_AGAIN(int attempt, int attempts) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Trying again, " + attempt + " of " + attempts + ".";
                case GERMAN -> "Neuer Versuch, " + attempt + " von " + attempts + ".";
                case SPANISH -> "Intentándolo de nuevo, " + attempt + " de " + attempts + ".";
                case JAPANESE -> "再試行しています（" + attempt + "/" + attempts + "）。";
                case CHINESE -> "正在重试（第 " + attempt + " 次，共 " + attempts + " 次）。";
            };
        }

        public String THE_GENIE_COULD_NOT_TAKE_THAT(String reason) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox could not accept that: " + reason;
                    case GERMAN -> "Die Sandbox konnte das nicht annehmen: " + reason;
                    case SPANISH -> "El sandbox no pudo aceptar eso: " + reason;
                    case JAPANESE -> "サンドボックスはそれを受け付けられませんでした：" + reason;
                    case CHINESE -> "沙箱无法接受该请求：" + reason;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie could not take that: " + reason;
                case GERMAN -> "Das konnte der Dschinn nicht annehmen: " + reason;
                case SPANISH -> "El genio no pudo aceptar eso: " + reason;
                case JAPANESE -> "ジーニーはそれを受け付けられませんでした：" + reason;
                case CHINESE -> "精灵无法接受该请求：" + reason;
            };
        }

        public String IS_LISTENING(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " is ready.";
                    case GERMAN -> name + " ist bereit.";
                    case SPANISH -> name + " está listo.";
                    case JAPANESE -> name + " は待機中です。";
                    case CHINESE -> name + " 已就绪。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is listening.";
                case GERMAN -> name + " hört zu.";
                case SPANISH -> name + " te escucha.";
                case JAPANESE -> name + " が聞いています。";
                case CHINESE -> name + " 正在聆听。";
            };
        }

        public String IS_WAKING(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " is starting.";
                    case GERMAN -> name + " startet.";
                    case SPANISH -> name + " se está iniciando.";
                    case JAPANESE -> name + " を起動しています。";
                    case CHINESE -> name + " 正在启动。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is waking.";
                case GERMAN -> name + " wacht auf.";
                case SPANISH -> name + " se está despertando.";
                case JAPANESE -> name + " が起きようとしています。";
                case CHINESE -> name + " 正在醒来。";
            };
        }

        public String IS_GOING_BACK_INTO_THE_LAMP(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " is stopping.";
                    case GERMAN -> name + " wird gestoppt.";
                    case SPANISH -> name + " se está deteniendo.";
                    case JAPANESE -> name + " を停止しています。";
                    case CHINESE -> name + " 正在停止。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is going back into the lamp.";
                case GERMAN -> name + " kehrt in die Lampe zurück.";
                case SPANISH -> name + " está volviendo a la lámpara.";
                case JAPANESE -> name + " はランプに戻ろうとしています。";
                case CHINESE -> name + " 正在回到神灯里。";
            };
        }

        public String IS_IN_THE_LAMP(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " is stopped.";
                    case GERMAN -> name + " ist gestoppt.";
                    case SPANISH -> name + " está detenido.";
                    case JAPANESE -> name + " は停止中です。";
                    case CHINESE -> name + " 已停止。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is in the lamp.";
                case GERMAN -> name + " ist in der Lampe.";
                case SPANISH -> name + " está en la lámpara.";
                case JAPANESE -> name + " はランプの中にいます。";
                case CHINESE -> name + " 在神灯里。";
            };
        }

        public String COULD_NOT_WAKE(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " could not start.";
                    case GERMAN -> name + " ließ sich nicht starten.";
                    case SPANISH -> name + " no pudo iniciarse.";
                    case JAPANESE -> name + " を起動できませんでした。";
                    case CHINESE -> name + " 未能启动。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " could not wake.";
                case GERMAN -> name + " ließ sich nicht wecken.";
                case SPANISH -> name + " no pudo despertar.";
                case JAPANESE -> name + " を起こせませんでした。";
                case CHINESE -> name + " 没能醒来。";
            };
        }

        public String ASK_FOR_ANYTHING_IT_HAS_A_DESKTOP_AND_A_SHELL_OF_ITS_OWN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Prompt the agent. It has its own desktop and shell, and hands you files it creates.";
                    case GERMAN -> "Gib dem Agenten eine Aufgabe. Er hat einen eigenen Desktop und eine eigene Shell und gibt dir die Dateien, die er erstellt.";
                    case SPANISH -> "Pídele algo al agente. Tiene su propio escritorio y su propia terminal, y te entrega los archivos que crea.";
                    case JAPANESE -> "エージェントに指示してください。専用のデスクトップとシェルを持ち、作ったファイルを渡します。";
                    case CHINESE -> "向智能体发出指令。它有自己的桌面和 shell，还会把创建的文件交给你。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Ask for anything. It has a desktop and a shell of its own, and hands you files it makes.";
                case GERMAN -> "Bitte ihn um alles, was du brauchst. Er hat einen eigenen Desktop und eine eigene Shell und gibt dir die Dateien, die er erstellt.";
                case SPANISH -> "Pídele lo que quieras. Tiene su propio escritorio y su propia terminal, y te entrega los archivos que crea.";
                case JAPANESE -> "何でも頼んでください。専用のデスクトップとシェルを持ち、作ったファイルを渡してくれます。";
                case CHINESE -> "有什么需要尽管说。它有自己的桌面和 shell，还会把创建的文件交给你。";
            };
        }

        public String ITS_SANDBOX_IS_STARTING_THE_VERY_FIRST_TIME_IT_IS_MADE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox is starting. The first time, it is created, which takes several minutes.";
                    case GERMAN -> "Die Sandbox startet. Beim ersten Mal wird sie angelegt, das dauert einige Minuten.";
                    case SPANISH -> "El sandbox se está iniciando. La primera vez hay que crearlo, y eso tarda varios minutos.";
                    case JAPANESE -> "サンドボックスを起動しています。初回はサンドボックスの作成から行うため、数分かかります。";
                    case CHINESE -> "沙箱正在启动。第一次需要先创建沙箱，这需要几分钟。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Its sandbox is starting. The very first time, the sandbox is made, which takes several minutes.";
                case GERMAN -> "Seine Sandbox startet. Beim allerersten Mal wird sie erst angelegt, das dauert einige Minuten.";
                case SPANISH -> "Su sandbox se está iniciando. La primera vez hay que crearlo, y eso tarda varios minutos.";
                case JAPANESE -> "サンドボックスを起動しています。初回はサンドボックスの作成から行うため、数分かかります。";
                case CHINESE -> "它的沙箱正在启动。第一次需要先创建沙箱，这需要几分钟。";
            };
        }

        public String ITS_SANDBOX_IS_STOPPING_ITS_HOME_AND_CONVERSATIONS_ARE_KEPT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox is stopping. Its home directory and conversations are kept for when it starts again.";
                    case GERMAN -> "Die Sandbox wird gestoppt. Ihr Home-Verzeichnis und die Gespräche bleiben erhalten, bis sie wieder gestartet wird.";
                    case SPANISH -> "El sandbox se está deteniendo. Su directorio home y las conversaciones se conservan para cuando vuelva a iniciarse.";
                    case JAPANESE -> "サンドボックスを停止しています。ホームディレクトリと会話は、次に起動するときのために残ります。";
                    case CHINESE -> "沙箱正在停止。主目录和对话都会保留，等它再次启动。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Its sandbox is stopping. Its home and conversations are kept, for when it wakes again.";
                case GERMAN -> "Seine Sandbox wird beendet. Sein Zuhause und die Gespräche bleiben erhalten, bis er wieder aufwacht.";
                case SPANISH -> "Su sandbox se está deteniendo. Su hogar y las conversaciones se conservan para cuando vuelva a despertar.";
                case JAPANESE -> "サンドボックスを止めています。ホームと会話は、次に起きるときのために残ります。";
                case CHINESE -> "它的沙箱正在停止。主目录和对话都会保留，等它再次醒来。";
            };
        }

        public String WAKE_IT_TO_TALK_IT_KEEPS_ITS_OWN_DESKTOP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start the sandbox to prompt the agent. It keeps its own desktop, isolated from yours.";
                    case GERMAN -> "Starte die Sandbox, um den Agenten zu beauftragen. Sie hat einen eigenen Desktop, sicher getrennt von deinem.";
                    case SPANISH -> "Inicia el sandbox para escribir al agente. Tiene su propio escritorio, aislado del tuyo.";
                    case JAPANESE -> "指示するにはサンドボックスを起動してください。あなたのデスクトップから分離された専用のデスクトップを持っています。";
                    case CHINESE -> "启动沙箱即可向智能体发出指令。它有自己的桌面，与你的桌面隔离。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Wake it to talk. It keeps its own desktop, safely away from yours.";
                case GERMAN -> "Wecke ihn, um mit ihm zu reden. Er hat seinen eigenen Desktop, sicher getrennt von deinem.";
                case SPANISH -> "Despiértalo para hablar. Tiene su propio escritorio, a salvo y separado del tuyo.";
                case JAPANESE -> "話すには起こしてください。あなたのデスクトップから安全に切り離された、専用のデスクトップを持っています。";
                case CHINESE -> "唤醒它即可交谈。它有自己的桌面，与你的桌面安全隔离。";
            };
        }

        public String WHAT_WENT_WRONG_IS_SAID_BELOW_TRY_AGAIN_ONCE_THAT_IS_SORTED_OUT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What went wrong is said below. Try again once that is sorted out.";
                case GERMAN -> "Was schiefgelaufen ist, steht unten. Versuch es noch einmal, sobald das behoben ist.";
                case SPANISH -> "Abajo se explica qué salió mal. Vuelve a intentarlo cuando esté resuelto.";
                case JAPANESE -> "問題の内容は下に表示されています。解決したら、もう一度お試しください。";
                case CHINESE -> "出错原因见下方。问题解决后请再试一次。";
            };
        }

        public String OUTBOX() {
            return switch (lang.spoken()) {
                case ENGLISH -> "OUTBOX";
                case GERMAN -> "AUSGANG";
                case SPANISH -> "BANDEJA DE SALIDA";
                case JAPANESE -> "受け取ったファイル";
                case CHINESE -> "收到的文件";
            };
        }

        public String DELETE_FROM_THE_OUTBOX(String file) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete " + file + " from the outbox";
                case GERMAN -> file + " aus dem Ausgang löschen";
                case SPANISH -> "Eliminar " + file + " de la bandeja de salida";
                case JAPANESE -> file + " を受け取ったファイルから削除";
                case CHINESE -> "从收到的文件中删除 " + file;
            };
        }

        public String SAVE_SOMEWHERE_ON_THIS_COMPUTER_OR_DRAG_IT_WHERE_YOU_WANT_IT(String file) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save " + file + " somewhere on this computer, or drag it where you want it";
                case GERMAN -> file + " irgendwo auf diesem Rechner speichern, oder dorthin ziehen, wo du es haben willst";
                case SPANISH -> "Guardar " + file + " en algún lugar de este equipo, o arrástralo adonde lo quieras";
                case JAPANESE -> file + " をこのコンピューターに保存、または置きたい場所へドラッグ";
                case CHINESE -> "将 " + file + " 保存到这台电脑上，或把它拖到你想放的地方";
            };
        }

        public String IS_ANSWERING_IN_ANOTHER_CONVERSATION(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is answering in another conversation. Write here once it is done.";
                case GERMAN -> name + " antwortet gerade in einem anderen Gespräch. Schreib hier, sobald das erledigt ist.";
                case SPANISH -> name + " está respondiendo en otra conversación. Escribe aquí cuando termine.";
                case JAPANESE -> name + " は別の会話で回答中です。終わったら、ここに書いてください。";
                case CHINESE -> name + " 正在另一个对话中回答。等它答完再在这里输入。";
            };
        }

        public String ATTACH_FILES_TO_MESSAGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Attach files to message";
                case GERMAN -> "Dateien an die Nachricht anhängen";
                case SPANISH -> "Adjuntar archivos al mensaje";
                case JAPANESE -> "メッセージにファイルを添付";
                case CHINESE -> "将文件附加到消息";
            };
        }

        public String GIVE_FILE_DIRECTLY_TO_INBOX() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Put a file directly in the inbox…";
                case GERMAN -> "Datei direkt in den Posteingang legen…";
                case SPANISH -> "Poner un archivo directamente en la bandeja de entrada…";
                case JAPANESE -> "受信トレイにファイルを直接入れる…";
                case CHINESE -> "将文件直接放入收件箱…";
            };
        }

        public String DROP_HERE_FOR(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Drop here for " + name;
                case GERMAN -> "Hier ablegen für " + name;
                case SPANISH -> "Suelta aquí para " + name;
                case JAPANESE -> "ここにドロップして " + name + " に渡す";
                case CHINESE -> "拖放到这里，交给 " + name;
            };
        }

        public String EACH_FILE_LANDS_IN_INBOX() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Each file lands in ~/inbox";
                case GERMAN -> "Jede Datei landet in ~/inbox";
                case SPANISH -> "Cada archivo llega a ~/inbox";
                case JAPANESE -> "ファイルはそれぞれ ~/inbox に届きます";
                case CHINESE -> "每个文件都会放进 ~/inbox";
            };
        }

        public String DROP_TO_ATTACH_TO_YOUR_MESSAGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Drop to attach to your message";
                case GERMAN -> "Hier ablegen, um Dateien an deine Nachricht anzuhängen";
                case SPANISH -> "Suelta los archivos para adjuntarlos a tu mensaje";
                case JAPANESE -> "ドロップしてメッセージに添付";
                case CHINESE -> "拖放文件以附加到消息";
            };
        }

        public String FILES_STAY_IN_YOUR_DRAFT_UNTIL_YOU_SEND() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Files stay in your draft until you send it";
                case GERMAN -> "Die Dateien bleiben bis zum Senden im Entwurf";
                case SPANISH -> "Los archivos quedan en el borrador hasta que lo envíes";
                case JAPANESE -> "送信するまでファイルは下書きに残ります";
                case CHINESE -> "发送前，文件会留在草稿中";
            };
        }

        public String RETURN_SENDS_SHIFT_AND_RETURN_STARTS_A_NEW_LINE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Return sends; Shift and Return starts a new line";
                case GERMAN -> "Eingabe sendet, Umschalt+Eingabe beginnt eine neue Zeile";
                case SPANISH -> "Intro envía; Mayús+Intro empieza una línea nueva";
                case JAPANESE -> "Enter で送信、Shift ＋ Enter で改行";
                case CHINESE -> "按 Enter 发送，按 Shift + Enter 换行";
            };
        }

        public String SENT_ATTACHMENTS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Please look at the attached files.";
                case GERMAN -> "Bitte sieh dir die angehängten Dateien an.";
                case SPANISH -> "Por favor, revisa los archivos adjuntos.";
                case JAPANESE -> "添付ファイルを見てください。";
                case CHINESE -> "请查看附件。";
            };
        }

        public String ATTACHMENT_LIMIT_REACHED(int limit) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Up to " + limit + " attachments per message. Extra files weren’t added.";
                case GERMAN -> "Höchstens " + limit + " Anhänge pro Nachricht. Weitere Dateien wurden nicht hinzugefügt.";
                case SPANISH -> "Hasta " + limit + " archivos adjuntos por mensaje. No se añadieron los demás archivos.";
                case JAPANESE -> "1 件のメッセージに添付できるのは " + limit + " ファイルまでです。超過分は追加されませんでした。";
                case CHINESE -> "每条消息最多可添加 " + limit + " 个附件。超出数量的文件未添加。";
            };
        }

        public String REMOVE_ATTACHMENT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove attachment";
                case GERMAN -> "Anhang entfernen";
                case SPANISH -> "Quitar archivo adjunto";
                case JAPANESE -> "添付ファイルを削除";
                case CHINESE -> "移除附件";
            };
        }

        public String THE_FILE_COULD_NOT_BE_ATTACHED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Could not attach the file. Choose a readable file of at most 16 MiB.";
                case GERMAN -> "Datei konnte nicht angehängt werden. Wähle eine lesbare Datei mit höchstens 16 MiB.";
                case SPANISH -> "No se pudo adjuntar el archivo. Elige un archivo legible de hasta 16 MiB.";
                case JAPANESE -> "ファイルを添付できませんでした。読み取り可能な 16 MiB 以下のファイルを選んでください。";
                case CHINESE -> "无法添加附件。请选择可读取且不超过 16 MiB 的文件。";
            };
        }

        public String THE_ATTACHMENTS_COULD_NOT_BE_SENT(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The message with attachments could not be sent: " + reason;
                case GERMAN -> "Die Nachricht mit Anhängen konnte nicht gesendet werden: " + reason;
                case SPANISH -> "No se pudo enviar el mensaje con archivos adjuntos: " + reason;
                case JAPANESE -> "添付ファイル付きのメッセージを送信できませんでした：" + reason;
                case CHINESE -> "无法发送带附件的消息：" + reason;
            };
        }

        public String THE_ATTACHMENTS_COULD_NOT_BE_REMOVED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The conversation was deleted, but its attachments could not be removed: " + reason;
                case GERMAN -> "Das Gespräch wurde gelöscht, aber seine Anhänge konnten nicht entfernt werden: " + reason;
                case SPANISH -> "Se eliminó la conversación, pero no se pudieron borrar sus archivos adjuntos: " + reason;
                case JAPANESE -> "会話を削除しましたが、添付ファイルは削除できませんでした：" + reason;
                case CHINESE -> "会话已删除，但无法删除附件：" + reason;
            };
        }

        public String SEND() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Send";
                case GERMAN -> "Senden";
                case SPANISH -> "Enviar";
                case JAPANESE -> "送信";
                case CHINESE -> "发送";
            };
        }

        public String NEW_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New conversation";
                case GERMAN -> "Neues Gespräch";
                case SPANISH -> "Nueva conversación";
                case JAPANESE -> "新しい会話";
                case CHINESE -> "新对话";
            };
        }

        public String START_A_NEW_CONVERSATION_OR_SELECT_ONE_IN_THE_TREE_TO_RETURN_TO_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Start a new conversation, or select a conversation in the tree to return to it";
                case GERMAN -> "Ein neues Gespräch beginnen, oder im Baum ein Gespräch auswählen, um dorthin zurückzukehren";
                case SPANISH -> "Empieza una conversación nueva, o selecciona una en el árbol para volver a ella";
                case JAPANESE -> "新しい会話を始めるか、ツリーで会話を選んでそこに戻ります";
                case CHINESE -> "开始新对话，或在树中选择一个对话以返回";
            };
        }

        public String WAKING(String name, String doing) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Starting " + name + ": " + doing + "…";
                    case GERMAN -> name + " wird gestartet: " + doing + "…";
                    case SPANISH -> "Iniciando " + name + ": " + doing + "…";
                    case JAPANESE -> name + " を起動しています：" + doing + "…";
                    case CHINESE -> "正在启动 " + name + "：" + doing + "…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Waking " + name + ": " + doing + "…";
                case GERMAN -> name + " wird geweckt: " + doing + "…";
                case SPANISH -> "Despertando a " + name + ": " + doing + "…";
                case JAPANESE -> name + " を起こしています：" + doing + "…";
                case CHINESE -> "正在唤醒 " + name + "：" + doing + "…";
            };
        }

        public String FALLING_ASLEEP(String name, String doing) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stopping " + name + ": " + doing + "…";
                    case GERMAN -> name + " wird gestoppt: " + doing + "…";
                    case SPANISH -> "Deteniendo " + name + ": " + doing + "…";
                    case JAPANESE -> name + " を停止しています：" + doing + "…";
                    case CHINESE -> "正在停止 " + name + "：" + doing + "…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Putting " + name + " to sleep: " + doing + "…";
                case GERMAN -> name + " schläft ein: " + doing + "…";
                case SPANISH -> "Durmiendo a " + name + ": " + doing + "…";
                case JAPANESE -> name + " を眠らせています：" + doing + "…";
                case CHINESE -> "正在让 " + name + " 入睡：" + doing + "…";
            };
        }

        public String THE_FOLDER_OF_ITS_LAMP_IS_GONE(String genie, String folder) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The folder of " + genie + "'s lamp is gone: " + folder + ". Once it is back, " + genie + " can be started again.";
                    case GERMAN -> "Der Ordner der Lampe von " + genie + " ist weg: " + folder + ". Sobald er wieder da ist, kann " + genie + " wieder gestartet werden.";
                    case SPANISH -> "La carpeta de la lámpara de " + genie + " ya no está: " + folder + ". En cuanto vuelva, se podrá iniciar " + genie + " de nuevo.";
                    case JAPANESE -> genie + " のランプのフォルダーが見つかりません: " + folder + "。フォルダーが戻れば、" + genie + " をまた起動できます。";
                    case CHINESE -> genie + " 的灯文件夹不见了：" + folder + "。文件夹恢复后，就可以再次启动 " + genie + "。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The folder of " + genie + "'s lamp is gone: " + folder + ". Once it is back, " + genie + " can be woken again.";
                case GERMAN -> "Der Ordner der Lampe von " + genie + " ist weg: " + folder + ". Sobald er wieder da ist, kann " + genie + " wieder geweckt werden.";
                case SPANISH -> "La carpeta de la lámpara de " + genie + " ya no está: " + folder + ". En cuanto vuelva, se podrá despertar a " + genie + " de nuevo.";
                case JAPANESE -> genie + " のランプのフォルダーが見つかりません: " + folder + "。フォルダーが戻れば、" + genie + " をまた起こせます。";
                case CHINESE -> genie + " 的神灯所在的文件夹不见了：" + folder + "。文件夹恢复后，就可以再次唤醒 " + genie + "。";
            };
        }

        public String IS_ASLEEP_ITS_SANDBOX_IS_OFF(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " is stopped. Its sandbox is off, its home directory and conversation are kept.";
                    case GERMAN -> name + " ist gestoppt. Die Sandbox ist aus, ihr Home-Verzeichnis und das Gespräch bleiben erhalten.";
                    case SPANISH -> name + " está detenido. Su sandbox está apagado; su directorio home y la conversación se conservan.";
                    case JAPANESE -> name + " は停止しています。サンドボックスは止まっていますが、ホームディレクトリと会話は残っています。";
                    case CHINESE -> name + " 已停止。它的沙箱已关闭，主目录和对话都会保留。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is asleep. Its sandbox is off, its home and conversation are kept.";
                case GERMAN -> name + " schläft. Seine Sandbox ist aus, sein Zuhause und das Gespräch bleiben erhalten.";
                case SPANISH -> name + " está dormido. Su sandbox está apagado; su hogar y la conversación se conservan.";
                case JAPANESE -> name + " は眠っています。サンドボックスは止まっていますが、ホームと会話は残っています。";
                case CHINESE -> name + " 正在休眠。它的沙箱已关闭，主目录和对话都会保留。";
            };
        }

        public String COULD_NOT_WAKE_BECAUSE(String name, String why) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " could not start: " + why;
                    case GERMAN -> name + " ließ sich nicht starten: " + why;
                    case SPANISH -> name + " no pudo iniciarse: " + why;
                    case JAPANESE -> name + " を起動できませんでした：" + why;
                    case CHINESE -> name + " 未能启动：" + why;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " could not wake: " + why;
                case GERMAN -> name + " ließ sich nicht wecken: " + why;
                case SPANISH -> name + " no pudo despertar: " + why;
                case JAPANESE -> name + " を起こせませんでした：" + why;
                case CHINESE -> name + " 没能醒来：" + why;
            };
        }

        public String TRY_AGAIN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Try again";
                case GERMAN -> "Noch einmal versuchen";
                case SPANISH -> "Volver a intentarlo";
                case JAPANESE -> "再試行";
                case CHINESE -> "重试";
            };
        }

        public String WAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start";
                    case GERMAN -> "Starten";
                    case SPANISH -> "Iniciar";
                    case JAPANESE -> "起動";
                    case CHINESE -> "启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Wake";
                case GERMAN -> "Wecken";
                case SPANISH -> "Despertar";
                case JAPANESE -> "起こす";
                case CHINESE -> "唤醒";
            };
        }

        public String EDIT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Edit";
                case GERMAN -> "Bearbeiten";
                case SPANISH -> "Editar";
                case JAPANESE -> "編集";
                case CHINESE -> "编辑";
            };
        }

        public String SEND_AND_FORK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Send and fork";
                case GERMAN -> "Senden & verzweigen";
                case SPANISH -> "Enviar y bifurcar";
                case JAPANESE -> "送信して分岐";
                case CHINESE -> "发送并创建分支";
            };
        }

        public String ASK_THIS_DIFFERENTLY_WHAT_FOLLOWED_IS_KEPT_AS_A_BRANCH() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Edit this question. What followed is kept, as a branch in the sandbox's conversations.";
                    case GERMAN -> "Diese Frage bearbeiten. Was danach kam, bleibt als Zweig in den Gesprächen der Sandbox erhalten.";
                    case SPANISH -> "Edita esta pregunta. Lo que siguió se conserva como una rama en las conversaciones del sandbox.";
                    case JAPANESE -> "この質問を編集します。その後のやり取りは、サンドボックスの会話の分岐として残ります。";
                    case CHINESE -> "编辑这个问题。之后的内容会作为分支保留在沙箱的对话中。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Ask this differently. What followed is kept, as a branch in the genie's conversations.";
                case GERMAN -> "Anders fragen. Was danach kam, bleibt als Zweig in den Gesprächen des Dschinns erhalten.";
                case SPANISH -> "Pregúntalo de otra forma. Lo que siguió se conserva como una rama en las conversaciones del genio.";
                case JAPANESE -> "聞き直します。その後のやり取りは、ジーニーの会話の分岐として残ります。";
                case CHINESE -> "换种问法。之后的内容会作为分支保留在精灵的对话中。";
            };
        }

        public String PREVIOUS_CONVERSATION_VERSION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Previous conversation version";
                case GERMAN -> "Vorherige Fassung des Gesprächs";
                case SPANISH -> "Versión anterior de la conversación";
                case JAPANESE -> "前の会話バージョン";
                case CHINESE -> "上一个对话版本";
            };
        }

        public String NEXT_CONVERSATION_VERSION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Next conversation version";
                case GERMAN -> "Nächste Fassung des Gesprächs";
                case SPANISH -> "Versión siguiente de la conversación";
                case JAPANESE -> "次の会話バージョン";
                case CHINESE -> "下一个对话版本";
            };
        }

        public String COPY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Copy";
                case GERMAN -> "Kopieren";
                case SPANISH -> "Copiar";
                case JAPANESE -> "コピー";
                case CHINESE -> "复制";
            };
        }

        public String COPY_YOUR_MESSAGE_AS_YOU_WROTE_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Copy your message as you wrote it";
                case GERMAN -> "Deine Nachricht so kopieren, wie du sie geschrieben hast";
                case SPANISH -> "Copiar tu mensaje tal como lo escribiste";
                case JAPANESE -> "自分のメッセージをそのままコピー";
                case CHINESE -> "按原样复制你的消息";
            };
        }

        public String COPY_THE_ANSWER_AS_THE_GENIE_WROTE_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Copy the answer, as the agent wrote it";
                    case GERMAN -> "Die Antwort so kopieren, wie der Agent sie geschrieben hat";
                    case SPANISH -> "Copiar la respuesta tal como la escribió el agente";
                    case JAPANESE -> "エージェントが書いたとおりに回答をコピー";
                    case CHINESE -> "按智能体写下的原样复制回答";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Copy the answer, as the genie wrote it";
                case GERMAN -> "Die Antwort so kopieren, wie der Dschinn sie geschrieben hat";
                case SPANISH -> "Copiar la respuesta tal como la escribió el genio";
                case JAPANESE -> "ジーニーが書いたとおりに回答をコピー";
                case CHINESE -> "按精灵写下的原样复制回答";
            };
        }

        public String THINKING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "thinking";
                case GERMAN -> "denkt nach";
                case SPANISH -> "pensando";
                case JAPANESE -> "考え中";
                case CHINESE -> "思考中";
            };
        }

        public String THOUGHT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "thought";
                case GERMAN -> "hat nachgedacht";
                case SPANISH -> "ha pensado";
                case JAPANESE -> "考えました";
                case CHINESE -> "已思考";
            };
        }

        public String THOUGHT_ENTRY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "thought";
                case GERMAN -> "Gedanke";
                case SPANISH -> "pensamiento";
                case JAPANESE -> "思考";
                case CHINESE -> "思考";
            };
        }

        public String CLICK_TO_FOLD_THE_THOUGHTS_AWAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to fold the thoughts away";
                case GERMAN -> "Klicken, um die Gedanken einzuklappen";
                case SPANISH -> "Haz clic para plegar lo que pensó";
                case JAPANESE -> "クリックで思考を折りたたむ";
                case CHINESE -> "点击收起思考过程";
            };
        }

        public String CLICK_TO_SEE_WHAT_THE_GENIE_THINKS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Click to see the agent's reasoning";
                    case GERMAN -> "Klicken, um die Überlegungen des Agenten zu sehen";
                    case SPANISH -> "Haz clic para ver el razonamiento del agente";
                    case JAPANESE -> "クリックでエージェントの思考を表示";
                    case CHINESE -> "点击查看智能体的思考过程";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to see what the genie thinks";
                case GERMAN -> "Klicken, um zu sehen, was der Dschinn denkt";
                case SPANISH -> "Haz clic para ver qué piensa el genio";
                case JAPANESE -> "クリックでジーニーの考えを表示";
                case CHINESE -> "点击查看精灵的思考过程";
            };
        }

        public String YOUR_MESSAGE_WAITS_UNTIL_THIS_JOB_IS_DONE(String job) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> job + ". The agent handles one run at a time, so your message waits until this job is done.";
                    case GERMAN -> job + ". Der Agent führt immer einen Lauf zur Zeit aus, deshalb wartet deine Nachricht, bis dieser Auftrag fertig ist.";
                    case SPANISH -> job + ". El agente hace una ejecución cada vez, así que tu mensaje espera a que termine esta tarea.";
                    case JAPANESE -> job + "。エージェントは一度に 1 つの実行だけを行うため、このジョブが終わるまでメッセージは待機します。";
                    case CHINESE -> job + "。智能体一次只处理一个运行，所以你的消息要等这项任务完成后才会处理。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> job + ". The genie does one thing at a time, so your message waits until this job is done.";
                case GERMAN -> job + ". Der Dschinn erledigt eins nach dem anderen, deshalb wartet deine Nachricht, bis dieser Auftrag fertig ist.";
                case SPANISH -> job + ". El genio hace una cosa cada vez, así que tu mensaje espera a que termine esta tarea.";
                case JAPANESE -> job + "。ジーニーは一度に一つのことしかしないため、このジョブが終わるまでメッセージは待機します。";
                case CHINESE -> job + "。精灵一次只做一件事，所以你的消息要等这项任务完成后才会处理。";
            };
        }

        public String RUNNING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "running…";
                case GERMAN -> "läuft…";
                case SPANISH -> "en curso…";
                case JAPANESE -> "実行中…";
                case CHINESE -> "运行中…";
            };
        }

        public String FAILED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "failed";
                case GERMAN -> "fehlgeschlagen";
                case SPANISH -> "falló";
                case JAPANESE -> "失敗";
                case CHINESE -> "失败";
            };
        }

        public String CLICK_TO_SEE_ALL_OF_WHAT_IT_DOES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to see all of what it does";
                case GERMAN -> "Klicken, um alles zu sehen, was es tut";
                case SPANISH -> "Haz clic para ver todo lo que hace";
                case JAPANESE -> "クリックで内容をすべて表示";
                case CHINESE -> "点击查看完整内容";
            };
        }

        public String CLICK_TO_CUT_IT_SHORT_AGAIN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to cut it short again";
                case GERMAN -> "Klicken, um es wieder zu kürzen";
                case SPANISH -> "Haz clic para acortarlo de nuevo";
                case JAPANESE -> "クリックで再び短く表示";
                case CHINESE -> "点击再次缩短";
            };
        }

        public String CLICK_TO_SEE_WHAT_IT_PRINTED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to see what it printed";
                case GERMAN -> "Klicken, um die Ausgabe zu sehen";
                case SPANISH -> "Haz clic para ver lo que mostró";
                case JAPANESE -> "クリックで出力を表示";
                case CHINESE -> "点击查看输出";
            };
        }

        public String SAVE_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save…";
                case GERMAN -> "Speichern…";
                case SPANISH -> "Guardar…";
                case JAPANESE -> "保存…";
                case CHINESE -> "保存…";
            };
        }

        public String IS_DOING_A_SCHEDULED_JOB_FIRST(String name, String job) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> name + " is running a scheduled job first: " + job;
                    case GERMAN -> name + " führt zuerst einen geplanten Auftrag aus: " + job;
                    case SPANISH -> name + " primero está ejecutando una tarea programada: " + job;
                    case JAPANESE -> name + " は先にスケジュールされたジョブを実行中です：" + job;
                    case CHINESE -> name + " 正在先执行一项计划任务：" + job;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is doing a scheduled job first: " + job;
                case GERMAN -> name + " erledigt zuerst einen geplanten Auftrag: " + job;
                case SPANISH -> name + " primero está haciendo una tarea programada: " + job;
                case JAPANESE -> name + " は先にスケジュールされたジョブを実行中です：" + job;
                case CHINESE -> name + " 正在先执行一项计划任务：" + job;
            };
        }

        public String IS_THINKING(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is thinking";
                case GERMAN -> name + " denkt nach";
                case SPANISH -> name + " está pensando";
                case JAPANESE -> name + " が考えています";
                case CHINESE -> name + " 正在思考";
            };
        }

        public String IS_THINKING_WITH_A_MODEL_ON_THIS_COMPUTER(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> name + " is thinking. On this computer, an answer can take several minutes to begin";
                case GERMAN -> name + " denkt nach. Auf diesem Rechner kann es einige Minuten dauern, bis eine Antwort beginnt";
                case SPANISH -> name + " está pensando. En este equipo, una respuesta puede tardar varios minutos en empezar";
                case JAPANESE -> name + " が考えています。このコンピューターでは、回答が始まるまで数分かかることがあります";
                case CHINESE -> name + " 正在思考。在这台电脑上，可能需要几分钟才会开始回答";
            };
        }

        public String WRITTEN_BY(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Written by " + model;
                case GERMAN -> "Geschrieben von " + model;
                case SPANISH -> "Escrito por " + model;
                case JAPANESE -> model + " が書きました";
                case CHINESE -> "由 " + model + " 撰写";
            };
        }

        public String FIND_IN_THE_CONVERSATION_CTRL_F() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Find in the conversation (Ctrl+F)";
                case GERMAN -> "Im Gespräch suchen (Strg+F)";
                case SPANISH -> "Buscar en la conversación (Ctrl+F)";
                case JAPANESE -> "会話内を検索（Ctrl＋F）";
                case CHINESE -> "在对话中查找（Ctrl+F）";
            };
        }

        public String CLOSE_THE_SEARCH_ESCAPE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Close the search (Escape)";
                case GERMAN -> "Suche schließen (Esc)";
                case SPANISH -> "Cerrar la búsqueda (Esc)";
                case JAPANESE -> "検索を閉じる（Esc）";
                case CHINESE -> "关闭查找（Esc）";
            };
        }

        public String WHAT_TO_FIND_IN_THE_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What to find in the conversation";
                case GERMAN -> "Was im Gespräch gesucht wird";
                case SPANISH -> "Qué buscar en la conversación";
                case JAPANESE -> "会話内で探す言葉";
                case CHINESE -> "要在对话中查找的内容";
            };
        }

        public String PREVIOUS_MATCH_SHIFT_AND_RETURN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Previous match (Shift and Return)";
                case GERMAN -> "Vorheriger Treffer (Umschalt+Eingabe)";
                case SPANISH -> "Coincidencia anterior (Mayús+Intro)";
                case JAPANESE -> "前の一致（Shift ＋ Enter）";
                case CHINESE -> "上一个匹配（Shift + Enter）";
            };
        }

        public String NEXT_MATCH_RETURN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Next match (Return)";
                case GERMAN -> "Nächster Treffer (Eingabe)";
                case SPANISH -> "Coincidencia siguiente (Intro)";
                case JAPANESE -> "次の一致（Enter）";
                case CHINESE -> "下一个匹配（Enter）";
            };
        }
    }

    /// The words of the dialogs the window asks and tells the user things in.
    public record Dialogs(Lang lang) {
        /// `reason` is what Java said, or empty when there is simply no display.
        public String NO_WINDOW_CAN_BE_OPENED_HERE(String reason) {
            String app = lang.APP_NAME();
            String why = reason.isEmpty() ? "" : " (" + reason + ")";
            return switch (lang.spoken()) {
                case ENGLISH -> app + " needs a graphical desktop, and could not open a window here. Start it from a desktop session with X11 or Xwayland." + why;
                case GERMAN -> app + " braucht einen grafischen Desktop und konnte hier kein Fenster öffnen. Starte es in einer Desktop-Sitzung mit X11 oder Xwayland." + why;
                case SPANISH -> app + " necesita un escritorio gráfico y no pudo abrir una ventana aquí. Ábrelo desde una sesión de escritorio con X11 o Xwayland." + why;
                case JAPANESE -> app + " にはグラフィカルなデスクトップが必要ですが、ここではウィンドウを開けませんでした。X11 または Xwayland のあるデスクトップセッションから起動してください。" + why;
                case CHINESE -> app + " 需要图形桌面，但在这里无法打开窗口。请在带有 X11 或 Xwayland 的桌面会话中启动。" + why;
            };
        }

        public String GENIES_IS_ALREADY_OPEN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI is already open";
                    case GERMAN -> "Oillamp - GUI ist schon offen";
                    case SPANISH -> "Oillamp - GUI ya está abierto";
                    case JAPANESE -> "Oillamp - GUI はすでに開いています";
                    case CHINESE -> "Oillamp - GUI 已经打开了";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies is already open";
                case GERMAN -> "Genies ist schon offen";
                case SPANISH -> "Genies ya está abierto";
                case JAPANESE -> "Genies はすでに開いています";
                case CHINESE -> "Genies 已经打开了";
            };
        }

        public String GENIES_IS_OPEN_ALREADY_LOOK_FOR_ITS_WINDOW() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI is already open for you, and one at a time is enough: two would take the same sandboxes from each other. Look for its window.";
                    case GERMAN -> "Oillamp - GUI ist schon offen, und einmal reicht: Zweimal geöffnet würden sich die beiden dieselben Sandboxes gegenseitig wegnehmen. Such nach seinem Fenster.";
                    case SPANISH -> "Oillamp - GUI ya está abierto para ti, y basta con uno: dos se quitarían los mismos sandboxes el uno al otro. Busca su ventana.";
                    case JAPANESE -> "Oillamp - GUI はすでに開いています。開けるのは一つだけです。二つ開くと、同じサンドボックスを取り合ってしまいます。そのウィンドウを探してください。";
                    case CHINESE -> "Oillamp - GUI 已经打开了，一次开一个就够了：开两个会争抢同样的沙箱。请找到它的窗口。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies is already open for you, and one at a time is enough: two would take the same genies from each other. Look for its window.";
                case GERMAN -> "Genies ist schon offen, und einmal reicht: Zweimal geöffnet würden sich die beiden dieselben Dschinns gegenseitig wegnehmen. Such nach seinem Fenster.";
                case SPANISH -> "Genies ya está abierto para ti, y basta con uno: dos se quitarían los mismos genios el uno al otro. Busca su ventana.";
                case JAPANESE -> "Genies はすでに開いています。開けるのは一つだけです。二つ開くと、同じジーニーを取り合ってしまいます。そのウィンドウを探してください。";
                case CHINESE -> "Genies 已经打开了，一次开一个就够了：开两个会争抢同样的精灵。请找到它的窗口。";
            };
        }

        public String GENIES_IS_STILL_CLOSING_OPEN_IT_AGAIN_ONCE_ITS_WINDOW_HAS_GONE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI is still closing. Open it again once its window has gone.";
                    case GERMAN -> "Oillamp - GUI wird gerade noch geschlossen. Öffne es wieder, sobald sein Fenster verschwunden ist.";
                    case SPANISH -> "Oillamp - GUI todavía se está cerrando. Ábrelo de nuevo cuando su ventana haya desaparecido.";
                    case JAPANESE -> "Oillamp - GUI はまだ終了処理中です。ウィンドウが閉じたら、もう一度開いてください。";
                    case CHINESE -> "Oillamp - GUI 仍在关闭中。等它的窗口消失后，再重新打开。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies is still closing. Open it again once its window has gone.";
                case GERMAN -> "Genies wird gerade noch geschlossen. Öffne es wieder, sobald sein Fenster verschwunden ist.";
                case SPANISH -> "Genies todavía se está cerrando. Ábrelo de nuevo cuando su ventana haya desaparecido.";
                case JAPANESE -> "Genies はまだ終了処理中です。ウィンドウが閉じたら、もう一度開いてください。";
                case CHINESE -> "Genies 仍在关闭中。等它的窗口消失后，再重新打开。";
            };
        }

        public String DELETE_THE_CONVERSATION_FOR_GOOD_WITH_ALL_ITS_BRANCHES(String title) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete the conversation \"" + title + "\" for good, with all its branches?";
                case GERMAN -> "Das Gespräch „" + title + "“ mit allen Zweigen endgültig löschen?";
                case SPANISH -> "¿Eliminar para siempre la conversación «" + title + "», con todas sus ramas?";
                case JAPANESE -> "会話「" + title + "」を、すべての分岐ごと完全に削除しますか？";
                case CHINESE -> "要永久删除对话“" + title + "”及其所有分支吗？";
            };
        }

        public String DELETE_FROM_GENIES_OUTBOX_FOR_GOOD_SAVED_COPIES_STAY(String file, String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete \"" + file + "\" from " + genie + "'s outbox for good? Copies you saved on this computer stay where they are.";
                case GERMAN -> "„" + file + "“ endgültig aus dem Ausgang von " + genie + " löschen? Kopien, die du auf diesem Rechner gespeichert hast, bleiben, wo sie sind.";
                case SPANISH -> "¿Eliminar para siempre «" + file + "» de la bandeja de salida de " + genie + "? Las copias que guardaste en este equipo se quedan donde están.";
                case JAPANESE -> "「" + file + "」を " + genie + " から受け取ったファイルから完全に削除しますか？このコンピューターに保存したコピーはそのまま残ります。";
                case CHINESE -> "要从 " + genie + " 发来的文件中永久删除“" + file + "”吗？你保存在这台电脑上的副本会保留原处。";
            };
        }

        public String DELETE_A_FILE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete a file";
                case GERMAN -> "Datei löschen";
                case SPANISH -> "Eliminar un archivo";
                case JAPANESE -> "ファイルの削除";
                case CHINESE -> "删除文件";
            };
        }

        public String DELETE_A_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete a conversation";
                case GERMAN -> "Gespräch löschen";
                case SPANISH -> "Eliminar una conversación";
                case JAPANESE -> "会話の削除";
                case CHINESE -> "删除对话";
            };
        }

        public String DELETE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete";
                case GERMAN -> "Löschen";
                case SPANISH -> "Eliminar";
                case JAPANESE -> "削除";
                case CHINESE -> "删除";
            };
        }

        public String KEEP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Keep";
                case GERMAN -> "Behalten";
                case SPANISH -> "Conservar";
                case JAPANESE -> "残す";
                case CHINESE -> "保留";
            };
        }

        public String A_NEW_NAME_FOR(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A new name for " + name + ":";
                case GERMAN -> "Neuer Name für " + name + ":";
                case SPANISH -> "Nuevo nombre para " + name + ":";
                case JAPANESE -> name + " の新しい名前：";
                case CHINESE -> name + " 的新名称：";
            };
        }

        public String RENAME_A_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Rename a sandbox";
                    case GERMAN -> "Sandbox umbenennen";
                    case SPANISH -> "Cambiar el nombre de un sandbox";
                    case JAPANESE -> "サンドボックスの名前の変更";
                    case CHINESE -> "重命名沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Rename a genie";
                case GERMAN -> "Dschinn umbenennen";
                case SPANISH -> "Cambiar el nombre de un genio";
                case JAPANESE -> "ジーニーの名前の変更";
                case CHINESE -> "重命名精灵";
            };
        }

        public String WORKSPACE_IS_IN_YOUR_FOLDER_NOW_IT_IS_A_LINK_NOT_A_COPY(String genie, boolean now, String folder, String link) {
            return switch (lang.spoken()) {
                case ENGLISH ->
                    genie + "'s workspace " + (now ? "is" : "was") + " in your " + folder + (now ? " now" : " already")
                    + ", as \"" + link + "\".\nIt is a link, not a copy: " + genie + " sees what you change there.";
                case GERMAN -> "Der Arbeitsbereich von " + genie + " " + (now ? "liegt jetzt" : "lag schon") + " in deinem Ordner " + folder + ", als „" + link + "“.\nEs ist eine Verknüpfung, keine Kopie: " + genie + " sieht, was du dort änderst.";
                case SPANISH -> "El espacio de trabajo de " + genie + " " + (now ? "ahora está" : "ya estaba") + " en tu carpeta " + folder + ", como «" + link + "».\nEs un enlace, no una copia: " + genie + " ve lo que cambies allí.";
                case JAPANESE -> genie + " のワークスペースは" + (now ? "" : "すでに") + "あなたの " + folder + " に「" + link + "」として" + (now ? "リンクされました" : "リンクされています") + "。\nコピーではなくリンクなので、そこで変更した内容は " + genie + " にも見えます。";
                case CHINESE -> genie + " 的工作区" + (now ? "现在" : "早已") + "以“" + link + "”的名称出现在你的 " + folder + " 中。\n这是链接而不是副本：你在那里做的修改，" + genie + " 都能看到。";
            };
        }

        public String LINKED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Linked";
                case GERMAN -> "Verknüpft";
                case SPANISH -> "Enlazado";
                case JAPANESE -> "リンクしました";
                case CHINESE -> "已链接";
            };
        }

        public String COULD_NOT_LINK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Could not link";
                case GERMAN -> "Verknüpfen fehlgeschlagen";
                case SPANISH -> "No se pudo enlazar";
                case JAPANESE -> "リンクできませんでした";
                case CHINESE -> "无法链接";
            };
        }

        public String THINGS_WENT_WRONG_THAT_GENIES_DID_NOT_EXPECT(int count) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> count == 1 ? "An unexpected error occurred." : count + " unexpected errors occurred.";
                    case GERMAN -> count == 1 ? "Ein unerwarteter Fehler ist aufgetreten." : count + " unerwartete Fehler sind aufgetreten.";
                    case SPANISH -> count == 1 ? "Se produjo un error inesperado." : count + " errores inesperados.";
                    case JAPANESE -> count == 1 ? "予期しないエラーが発生しました。" : "予期しないエラーが " + count + " 件発生しました。";
                    case CHINESE -> count == 1 ? "发生了 1 个未预期的错误。" : "发生了 " + count + " 个未预期的错误。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    count == 1
                    ? "Something went wrong that Genies did not expect."
                    : count + " things went wrong that Genies did not expect.";
                case GERMAN -> count == 1 ? "Etwas ist schiefgelaufen, womit Genies nicht gerechnet hat." : count + " Dinge sind schiefgelaufen, mit denen Genies nicht gerechnet hat.";
                case SPANISH -> count == 1 ? "Algo salió mal que Genies no esperaba." : count + " cosas salieron mal que Genies no esperaba.";
                case JAPANESE -> count == 1 ? "Genies が想定していなかった問題が発生しました。" : "Genies が想定していなかった問題が " + count + " 件発生しました。";
                case CHINESE -> count == 1 ? "发生了一个 Genies 没有预料到的问题。" : "发生了 " + count + " 个 Genies 没有预料到的问题。";
            };
        }

        public String WHAT_WENT_WRONG() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What went wrong";
                case GERMAN -> "Was schiefgelaufen ist";
                case SPANISH -> "Qué salió mal";
                case JAPANESE -> "発生した問題";
                case CHINESE -> "出了什么问题";
            };
        }

        public String GENIES_CARRIED_ON_ALL_OF_IT_IS_KEPT_IN(String log) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI kept running. All of it is kept in " + log + ", which helps whoever fixes it.";
                    case GERMAN -> "Oillamp - GUI läuft weiter. Alles Nähere steht in " + log + " – das hilft dem, der es behebt.";
                    case SPANISH -> "Oillamp - GUI siguió funcionando. Todo queda guardado en " + log + ", lo que ayudará a quien lo arregle.";
                    case JAPANESE -> "Oillamp - GUI は動作を続けています。詳細はすべて " + log + " に記録されているので、修正する人の役に立ちます。";
                    case CHINESE -> "Oillamp - GUI 仍在正常运行。完整信息已记录在 " + log + " 中，可供修复问题的人参考。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies carried on. All of it is kept in " + log + ", which helps whoever fixes it.";
                case GERMAN -> "Genies läuft weiter. Alles Nähere steht in " + log + " – das hilft dem, der es behebt.";
                case SPANISH -> "Genies sigue funcionando. Todo queda guardado en " + log + ", lo que ayudará a quien lo arregle.";
                case JAPANESE -> "Genies は動作を続けています。詳細はすべて " + log + " に記録されているので、修正する人の役に立ちます。";
                case CHINESE -> "Genies 仍在正常运行。完整信息已记录在 " + log + " 中，可供修复问题的人参考。";
            };
        }

        public String CLOSE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Close";
                case GERMAN -> "Schließen";
                case SPANISH -> "Cerrar";
                case JAPANESE -> "閉じる";
                case CHINESE -> "关闭";
            };
        }

        public String REMOVE_FROM_GENIES_ITS_LAMP_STAYS_WHERE_IT_IS(String name, String where) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Remove " + name + " from Oillamp - GUI? Its lamp stays where it is, at " + where + ", as it is, running if it runs.\nAdd it again with \"Add a lamp from elsewhere…\".";
                    case GERMAN -> name + " aus Oillamp - GUI entfernen? Die Lampe bleibt, wo und wie sie ist, unter " + where + ", und läuft weiter, falls sie läuft.\nMit „Lampe von anderswo hinzufügen…“ holst du sie wieder dazu.";
                    case SPANISH -> "¿Quitar a " + name + " de Oillamp - GUI? Su lámpara se queda donde está, en " + where + ", tal como está, y sigue en marcha si lo estaba.\nPuedes volver a añadirla con «Añadir una lámpara de otro sitio…».";
                    case JAPANESE -> name + " を Oillamp - GUI から外しますか？ランプは " + where + " にそのまま残り、動いていれば動き続けます。\n「ほかの場所のランプを追加…」で、もう一度追加できます。";
                    case CHINESE -> "要从 Oillamp - GUI 中移除 " + name + " 吗？它的灯会原样留在 " + where + "，如果正在运行，也会继续运行。\n可以通过“添加其他位置的灯…”重新添加。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Remove " + name + " from Genies? Its lamp stays where it is, at "
                    + where + ", as it is, running if it runs.\nAdd it again with \"Add a lamp from elsewhere…\".";
                case GERMAN -> name + " aus Genies entfernen? Seine Lampe bleibt, wo und wie sie ist, unter " + where + ", und läuft weiter, falls sie läuft.\nMit „Lampe von anderswo hinzufügen…“ holst du sie wieder dazu.";
                case SPANISH -> "¿Quitar a " + name + " de Genies? Su lámpara se queda donde está, en " + where + ", tal como está, y sigue en marcha si lo estaba.\nPuedes volver a añadirla con «Añadir una lámpara de otro sitio…».";
                case JAPANESE -> name + " を Genies から外しますか？ランプは " + where + " にそのまま残り、動いていれば動き続けます。\n「ほかの場所のランプを追加…」で、もう一度追加できます。";
                case CHINESE -> "要从 Genies 中移除 " + name + " 吗？它的神灯会原样留在 " + where + "，如果正在运行，也会继续运行。\n可以通过“添加其他位置的神灯…”重新添加。";
            };
        }

        public String REMOVE_A_LAMP_FROM_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Remove a lamp from Oillamp - GUI";
                    case GERMAN -> "Lampe aus Oillamp - GUI entfernen";
                    case SPANISH -> "Quitar una lámpara de Oillamp - GUI";
                    case JAPANESE -> "ランプを Oillamp - GUI から外す";
                    case CHINESE -> "从 Oillamp - GUI 中移除灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove a lamp from Genies";
                case GERMAN -> "Lampe aus Genies entfernen";
                case SPANISH -> "Quitar una lámpara de Genies";
                case JAPANESE -> "ランプを Genies から外す";
                case CHINESE -> "从 Genies 中移除神灯";
            };
        }

        public String REMOVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove";
                case GERMAN -> "Entfernen";
                case SPANISH -> "Quitar";
                case JAPANESE -> "外す";
                case CHINESE -> "移除";
            };
        }

        public String DELETE_FOR_GOOD_ITS_HOME_AND_YOUR_CONVERSATIONS_WITH_IT(String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Delete " + name + " for good? Its home directory, everything it made and your conversations with it are deleted.";
                    case GERMAN -> name + " endgültig löschen? Das Home-Verzeichnis, alles, was es erstellt hat, und deine Gespräche damit werden gelöscht.";
                    case SPANISH -> "¿Eliminar a " + name + " para siempre? Se borrarán su directorio home, todo lo que ha creado y tus conversaciones con él.";
                    case JAPANESE -> name + " を完全に削除しますか？ホームディレクトリと作ったものすべて、そしてこのサンドボックスとの会話が削除されます。";
                    case CHINESE -> "要永久删除 " + name + " 吗？它的主目录、它创建的一切以及你与它的对话都将被删除。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete " + name + " for good? Its home, everything it made and your conversations with it are deleted.";
                case GERMAN -> name + " endgültig löschen? Sein Zuhause, alles, was er gemacht hat, und deine Gespräche mit ihm werden gelöscht.";
                case SPANISH -> "¿Eliminar a " + name + " para siempre? Se borrarán su hogar, todo lo que ha creado y tus conversaciones con él.";
                case JAPANESE -> name + " を完全に削除しますか？ホームと作ったものすべて、そしてこのジーニーとの会話が削除されます。";
                case CHINESE -> "要永久删除 " + name + " 吗？它的主目录、它创建的一切以及你与它的对话都将被删除。";
            };
        }

        public String DELETE_A_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Delete a sandbox";
                    case GERMAN -> "Sandbox löschen";
                    case SPANISH -> "Eliminar un sandbox";
                    case JAPANESE -> "サンドボックスの削除";
                    case CHINESE -> "删除沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete a genie";
                case GERMAN -> "Dschinn löschen";
                case SPANISH -> "Eliminar un genio";
                case JAPANESE -> "ジーニーの削除";
                case CHINESE -> "删除精灵";
            };
        }

        public String ADD_A_LAMP_MADE_WITH_OILLAMP_AT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Add a lamp made with `oillamp at`";
                    case GERMAN -> "Eine mit `oillamp at` angelegte Lampe hinzufügen";
                    case SPANISH -> "Añadir una lámpara creada con `oillamp at`";
                    case JAPANESE -> "`oillamp at` で作ったランプを追加";
                    case CHINESE -> "添加用 `oillamp at` 创建的灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Add a lamp made with `oillamp at`";
                case GERMAN -> "Eine mit `oillamp at` angelegte Lampe hinzufügen";
                case SPANISH -> "Añadir una lámpara creada con `oillamp at`";
                case JAPANESE -> "`oillamp at` で作ったランプを追加";
                case CHINESE -> "添加用 `oillamp at` 创建的神灯";
            };
        }

        public String ADD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Add";
                case GERMAN -> "Hinzufügen";
                case SPANISH -> "Añadir";
                case JAPANESE -> "追加";
                case CHINESE -> "添加";
            };
        }

        public String NOT_A_LAMP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Not a lamp";
                    case GERMAN -> "Keine Lampe";
                    case SPANISH -> "No es una lámpara";
                    case JAPANESE -> "ランプではありません";
                    case CHINESE -> "不是灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Not a lamp";
                case GERMAN -> "Keine Lampe";
                case SPANISH -> "No es una lámpara";
                case JAPANESE -> "ランプではありません";
                case CHINESE -> "不是神灯";
            };
        }

        public String IS_ALREADY_A_GENIES_LAMP(String lamp) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> lamp + " is already a sandbox lamp managed by Oillamp - GUI.";
                    case GERMAN -> lamp + " ist bereits eine Sandbox-Lampe, verwaltet von Oillamp - GUI.";
                    case SPANISH -> lamp + " ya es una lámpara de sandbox gestionada por Oillamp - GUI.";
                    case JAPANESE -> lamp + " はすでに Oillamp - GUI が管理するサンドボックスのランプです。";
                    case CHINESE -> lamp + " 已经是 Oillamp - GUI 管理的沙箱灯。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> lamp + " is a genie's lamp already, kept by Genies itself.";
                case GERMAN -> lamp + " ist schon die Lampe eines Dschinns, von Genies selbst verwaltet.";
                case SPANISH -> lamp + " ya es la lámpara de un genio, guardada por Genies.";
                case JAPANESE -> lamp + " はすでにジーニーのランプで、Genies が管理しています。";
                case CHINESE -> lamp + " 已经是精灵的灯，由 Genies 保管。";
            };
        }

        public String IS_NO_LAMP(String lamp) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> lamp + " is not a lamp: it has no oillamp.toml and no .oillamp folder. `oillamp at " + lamp + "` makes one there.";
                    case GERMAN -> lamp + " ist keine Lampe: Es gibt keine oillamp.toml und keinen .oillamp-Ordner. `oillamp at " + lamp + "` legt dort eine an.";
                    case SPANISH -> lamp + " no es una lámpara: no tiene oillamp.toml ni una carpeta .oillamp. `oillamp at " + lamp + "` crea una allí.";
                    case JAPANESE -> lamp + " はランプではありません。oillamp.toml も .oillamp フォルダーもありません。`oillamp at " + lamp + "` で作成できます。";
                    case CHINESE -> lamp + " 不是灯：没有 oillamp.toml，也没有 .oillamp 文件夹。`oillamp at " + lamp + "` 可以在那里创建一个。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> lamp + " is no lamp: it has no oillamp.toml, nor a .oillamp folder. `oillamp at " + lamp + "` makes one there.";
                case GERMAN -> lamp + " ist keine Lampe: Es hat keine oillamp.toml und keinen .oillamp-Ordner. `oillamp at " + lamp + "` legt dort eine an.";
                case SPANISH -> lamp + " no es una lámpara: no tiene oillamp.toml ni una carpeta .oillamp. `oillamp at " + lamp + "` crea una allí.";
                case JAPANESE -> lamp + " はランプではありません。oillamp.toml も .oillamp フォルダーもありません。`oillamp at " + lamp + "` で作成できます。";
                case CHINESE -> lamp + " 不是神灯：没有 oillamp.toml，也没有 .oillamp 文件夹。`oillamp at " + lamp + "` 可以在那里创建一个。";
            };
        }

        public String GIVE_A_FILE(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Give " + name + " a file";
                case GERMAN -> name + " eine Datei geben";
                case SPANISH -> "Darle un archivo a " + name;
                case JAPANESE -> name + " にファイルを渡す";
                case CHINESE -> "给 " + name + " 一个文件";
            };
        }

        public String REPLACE_A_FILE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Replace a file";
                case GERMAN -> "Eine Datei ersetzen";
                case SPANISH -> "Reemplazar un archivo";
                case JAPANESE -> "ファイルを置き換える";
                case CHINESE -> "替换文件";
            };
        }

        public String IS_THERE_ALREADY_REPLACE_IT(String file) {
            return switch (lang.spoken()) {
                case ENGLISH -> "There is already a file " + file + " in this folder. Replace it?\nWhat is in it now is lost for good.";
                case GERMAN -> "In diesem Ordner gibt es schon eine Datei " + file + ". Ersetzen?\nIhr jetziger Inhalt geht endgültig verloren.";
                case SPANISH -> "Ya hay un archivo " + file + " en esta carpeta. ¿Reemplazarlo?\nSu contenido actual se perderá para siempre.";
                case JAPANESE -> "このフォルダーには " + file + " がすでにあります。置き換えますか？\n今の内容は完全に失われます。";
                case CHINESE -> "此文件夹中已有文件 " + file + "。要替换它吗？\n其当前内容将永久丢失。";
            };
        }

        public String REPLACE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Replace";
                case GERMAN -> "Ersetzen";
                case SPANISH -> "Reemplazar";
                case JAPANESE -> "置き換える";
                case CHINESE -> "替换";
            };
        }

        public String SAVE(String file) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save " + file;
                case GERMAN -> file + " speichern";
                case SPANISH -> "Guardar " + file;
                case JAPANESE -> file + " を保存";
                case CHINESE -> "保存 " + file;
            };
        }

        /// What the user is asked on closing Genies with `awake`, the names of the genies awake. On
        /// two lines, since a dialog does not wrap its text.
        public String ARE_AWAKE_PUT_THEM_TO_SLEEP_OR_KEEP_THEM_RUNNING_IN_THE_BACKGROUND(List<String> awake) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> listedInEnglish(awake) + (awake.size() == 1 ? " is" : " are") + " running. Stop " + (awake.size() == 1 ? "it" : "them") + ", or keep " + (awake.size() == 1 ? "it" : "them") + " running in the background?\nKept running, " + (awake.size() == 1 ? "it finishes its current run and keeps to its" : "they finish their current runs and keep to their") + " schedule, and Oillamp - GUI finds " + (awake.size() == 1 ? "it" : "them") + " again when it opens.";
                    case GERMAN -> awake.size() == 1 ? awake.getFirst() + " läuft. Sandbox stoppen oder im Hintergrund weiterlaufen lassen?\nLäuft sie weiter, beendet sie ihren aktuellen Lauf, hält sich an ihren Zeitplan, und Oillamp - GUI findet sie beim nächsten Öffnen wieder." : listedInGerman(awake) + " laufen. Sandboxes stoppen oder im Hintergrund weiterlaufen lassen?\nLaufen sie weiter, beenden sie ihre aktuellen Läufe, halten sich an ihren Zeitplan, und Oillamp - GUI findet sie beim nächsten Öffnen wieder.";
                    case SPANISH -> awake.size() == 1 ? awake.getFirst() + " está en marcha. ¿Detener el sandbox o dejarlo en marcha en segundo plano?\nSi sigue en marcha, termina su ejecución actual, cumple su programación y Oillamp - GUI lo vuelve a encontrar al abrirse." : listedInSpanish(awake) + " están en marcha. ¿Detener los sandboxes o dejarlos en marcha en segundo plano?\nSi siguen en marcha, terminan sus ejecuciones actuales, cumplen su programación y Oillamp - GUI los vuelve a encontrar al abrirse.";
                    case JAPANESE -> listedInJapanese(awake) + " は起動中です。停止しますか？それともバックグラウンドで動かしたままにしますか？\n動かしたままにすると、現在の実行を終えてスケジュールどおりに動き、次に Oillamp - GUI を開いたときにまた見つかります。";
                    case CHINESE -> {
                        String it = awake.size() == 1 ? "它" : "它们";
                        yield listedInChinese(awake) + " 正在运行。要停止沙箱，还是让" + it + "在后台继续运行？\n继续运行时，" + it + "会完成当前运行并按计划运行，下次打开 Oillamp - GUI 时会再次找到" + it + "。";
                    }
                };
            }
            boolean one = awake.size() == 1;
            return switch (lang.spoken()) {
                case ENGLISH -> {
                    String them = one ? "it" : "them";
                    yield listedInEnglish(awake) + (one ? " is" : " are") + " awake. Put " + them + " to sleep, or keep " + them
                        + " running in the background?\nKept running, "
                        + (one ? "it finishes what it is doing and keeps to its" : "they finish what they are doing and keep to their")
                        + " schedule, and Genies finds " + them + " again when it opens.";
                }
                case GERMAN -> one
                    ? awake.getFirst() + " ist wach. Soll er schlafen gehen oder im Hintergrund weiterlaufen?\n"
                        + "Läuft er weiter, macht er fertig, woran er gerade arbeitet, hält sich an seinen Zeitplan, und Genies findet ihn beim nächsten Öffnen wieder."
                    : listedInGerman(awake) + " sind wach. Sollen sie schlafen gehen oder im Hintergrund weiterlaufen?\n"
                        + "Laufen sie weiter, machen sie fertig, woran sie gerade arbeiten, halten sich an ihren Zeitplan, und Genies findet sie beim nächsten Öffnen wieder.";
                case SPANISH -> one
                    ? awake.getFirst() + " está despierto. ¿Lo duermes o lo dejas en marcha en segundo plano?\n"
                        + "Si sigue en marcha, termina lo que está haciendo, cumple su programación y Genies lo vuelve a encontrar al abrirse."
                    : listedInSpanish(awake) + " están despiertos. ¿Los duermes o los dejas en marcha en segundo plano?\n"
                        + "Si siguen en marcha, terminan lo que están haciendo, cumplen su programación y Genies los vuelve a encontrar al abrirse.";
                case JAPANESE -> listedInJapanese(awake) + " は起きています。眠らせますか？それともバックグラウンドで動かしたままにしますか？\n"
                    + "動かしたままにすると、今の作業を終えてスケジュールどおりに動き、次に Genies を開いたときにまた見つかります。";
                case CHINESE -> {
                    String it = one ? "它" : "它们";
                    yield listedInChinese(awake) + " 正醒着。让" + it + "休眠，还是让" + it + "在后台继续运行？\n"
                        + "继续运行时，" + it + "会做完手头的事并按计划运行，下次打开 Genies 时会再找到" + it + "。";
                }
            };
        }

        public String GENIES_ARE_AWAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Sandboxes are running";
                    case GERMAN -> "Sandboxes laufen";
                    case SPANISH -> "Hay sandboxes en marcha";
                    case JAPANESE -> "起動中のサンドボックスがあります";
                    case CHINESE -> "有沙箱正在运行";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies are awake";
                case GERMAN -> "Dschinns sind wach";
                case SPANISH -> "Hay genios despiertos";
                case JAPANESE -> "起きているジーニーがいます";
                case CHINESE -> "有精灵醒着";
            };
        }

        public String PUT_TO_SLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop sandboxes";
                    case GERMAN -> "Sandboxes stoppen";
                    case SPANISH -> "Detener sandboxes";
                    case JAPANESE -> "サンドボックスを停止";
                    case CHINESE -> "停止沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Put to sleep";
                case GERMAN -> "Schlafen legen";
                case SPANISH -> "Dormir";
                case JAPANESE -> "眠らせる";
                case CHINESE -> "休眠";
            };
        }

        public String KEEP_RUNNING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Keep running";
                case GERMAN -> "Weiterlaufen lassen";
                case SPANISH -> "Dejar en marcha";
                case JAPANESE -> "動かしたままにする";
                case CHINESE -> "继续运行";
            };
        }

        public String CANCEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Cancel";
                case GERMAN -> "Abbrechen";
                case SPANISH -> "Cancelar";
                case JAPANESE -> "キャンセル";
                case CHINESE -> "取消";
            };
        }

        /// The window's title while Genies closes and leaves the genies running.
        public String GENIES_LEAVING_THE_GENIES_RUNNING() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI — leaving the sandboxes running…";
                    case GERMAN -> "Oillamp - GUI — die Sandboxes laufen weiter…";
                    case SPANISH -> "Oillamp - GUI — los sandboxes siguen en marcha…";
                    case JAPANESE -> "Oillamp - GUI — サンドボックスを動かしたままにしています…";
                    case CHINESE -> "Oillamp - GUI — 沙箱将继续运行…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies — leaving the genies running…";
                case GERMAN -> "Genies — die Dschinns laufen weiter…";
                case SPANISH -> "Genies — los genios siguen en marcha…";
                case JAPANESE -> "Genies — ジーニーを動かしたままにしています…";
                case CHINESE -> "Genies — 精灵将继续运行…";
            };
        }

        /// The window's title while Genies closes and puts the genies to sleep.
        public String GENIES_PUTTING_THE_GENIES_TO_SLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI — stopping the sandboxes…";
                    case GERMAN -> "Oillamp - GUI — die Sandboxes werden gestoppt…";
                    case SPANISH -> "Oillamp - GUI — deteniendo los sandboxes…";
                    case JAPANESE -> "Oillamp - GUI — サンドボックスを停止しています…";
                    case CHINESE -> "Oillamp - GUI — 正在停止沙箱…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies — putting the genies to sleep…";
                case GERMAN -> "Genies — die Dschinns werden schlafen gelegt…";
                case SPANISH -> "Genies — durmiendo a los genios…";
                case JAPANESE -> "Genies — ジーニーを眠らせています…";
                case CHINESE -> "Genies — 正在让精灵休眠…";
            };
        }
    }

    /// The words of a genie's Actions page: what can be done with the genie as a whole.
    public record ActionsPage(Lang lang) {
        public String ACTIONS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Actions";
                case GERMAN -> "Aktionen";
                case SPANISH -> "Acciones";
                case JAPANESE -> "操作";
                case CHINESE -> "操作";
            };
        }

        public String WHAT_CAN_BE_DONE_WITH_IT_AS_A_WHOLE(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "What can be done with " + genie + " as a whole. A right-click on its card in your list offers the same.";
                case GERMAN -> "Was du mit " + genie + " als Ganzem tun kannst. Ein Rechtsklick auf seine Karte in deiner Liste bietet dasselbe.";
                case SPANISH -> "Lo que puedes hacer con " + genie + " en conjunto. Con clic derecho sobre su tarjeta en tu lista tienes lo mismo.";
                case JAPANESE -> genie + " 全体に対してできる操作です。一覧のカードを右クリックしても同じ操作ができます。";
                case CHINESE -> "可对 " + genie + " 整体进行的操作。在列表中右键单击它的卡片，也能进行同样的操作。";
            };
        }

        public String NAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Name";
                case GERMAN -> "Name";
                case SPANISH -> "Nombre";
                case JAPANESE -> "名前";
                case CHINESE -> "名称";
            };
        }

        public String ENTER_KEEPS_THE_NEW_NAME_ESCAPE_THE_ONE_IT_HAD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Enter keeps the new name, Escape the one it had.";
                case GERMAN -> "Eingabe übernimmt den neuen Namen, Esc behält den alten.";
                case SPANISH -> "Intro guarda el nombre nuevo; Esc conserva el que tenía.";
                case JAPANESE -> "Enter で新しい名前を確定、Esc で元の名前に戻します。";
                case CHINESE -> "按 Enter 保留新名称，按 Esc 恢复原名称。";
            };
        }

        public String WHAT_IT_IS_CALLED_IN_YOUR_LIST_AND_ABOVE_ITS_CHAT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What it is called in your list and above its chat.";
                case GERMAN -> "So heißt er in deiner Liste und über seinem Chat.";
                case SPANISH -> "Cómo se llama en tu lista y encima de su chat.";
                case JAPANESE -> "一覧とチャットの上に表示される名前です。";
                case CHINESE -> "它在列表中和聊天上方显示的名称。";
            };
        }

        public String RENAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Rename";
                case GERMAN -> "Umbenennen";
                case SPANISH -> "Cambiar el nombre";
                case JAPANESE -> "名前を変更";
                case CHINESE -> "重命名";
            };
        }

        public String CANCEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Cancel";
                case GERMAN -> "Abbrechen";
                case SPANISH -> "Cancelar";
                case JAPANESE -> "キャンセル";
                case CHINESE -> "取消";
            };
        }

        public String SAVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save";
                case GERMAN -> "Speichern";
                case SPANISH -> "Guardar";
                case JAPANESE -> "保存";
                case CHINESE -> "保存";
            };
        }

        public String NEW_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New conversation";
                case GERMAN -> "Neues Gespräch";
                case SPANISH -> "Nueva conversación";
                case JAPANESE -> "新しい会話";
                case CHINESE -> "新对话";
            };
        }

        public String START_AFRESH_WITH_IT_THIS_CONVERSATION_IS_KEPT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start afresh with " + genie + ", starting it first if it is stopped. This conversation is kept, to go back to.";
                    case GERMAN -> "Mit " + genie + " neu anfangen und sie vorher starten, falls sie gestoppt ist. Dieses Gespräch bleibt erhalten, du kannst später dorthin zurück.";
                    case SPANISH -> "Empezar de cero con " + genie + ", iniciándolo antes si está detenido. Esta conversación se conserva para poder volver a ella.";
                    case JAPANESE -> genie + " と新しく始めます。停止していれば先に起動します。この会話は残るので、あとで戻れます。";
                    case CHINESE -> "与 " + genie + " 重新开始，如果已停止会先启动它。此对话会保留，可以随时回来。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Start afresh with " + genie + ", waking it first if it sleeps. This conversation is kept, to go back to.";
                case GERMAN -> "Mit " + genie + " neu anfangen und ihn vorher wecken, falls er schläft. Dieses Gespräch bleibt erhalten, du kannst später dorthin zurück.";
                case SPANISH -> "Empezar de cero con " + genie + ", despertándolo antes si duerme. Esta conversación se conserva para poder volver a ella.";
                case JAPANESE -> genie + " と新しく始めます。眠っていれば先に起こします。この会話は残るので、あとで戻れます。";
                case CHINESE -> "与 " + genie + " 重新开始，如果它在休眠会先唤醒它。此对话会保留，可以随时回来。";
            };
        }

        public String START_A_NEW_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Start a new conversation";
                case GERMAN -> "Neues Gespräch beginnen";
                case SPANISH -> "Empezar una conversación nueva";
                case JAPANESE -> "新しい会話を始める";
                case CHINESE -> "开始新对话";
            };
        }

        public String SAVE_NOW() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Save snapshot";
                    case GERMAN -> "Snapshot sichern";
                    case SPANISH -> "Guardar instantánea";
                    case JAPANESE -> "スナップショットを保存";
                    case CHINESE -> "保存快照";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Save now";
                case GERMAN -> "Jetzt sichern";
                case SPANISH -> "Guardar ahora";
                case JAPANESE -> "今すぐ保存";
                case CHINESE -> "立即保存";
            };
        }

        public String SAVE_ITS_HOME_AS_IT_IS_NOW(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Save " + genie + "'s home directory as it is now: a snapshot in its history to go back to.";
                    case GERMAN -> "Das Home-Verzeichnis von " + genie + " so sichern, wie es jetzt ist: ein Snapshot im Verlauf, zu dem du zurückkehren kannst.";
                    case SPANISH -> "Guardar el directorio home de " + genie + " tal como está ahora: una instantánea de su historial a la que volver.";
                    case JAPANESE -> genie + " のホームディレクトリを今の状態で保存します。履歴に、あとで戻れるスナップショットが加わります。";
                    case CHINESE -> "按当前状态保存 " + genie + " 的主目录：在历史中留下一个可以回到的快照。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Save " + genie + "'s home as it is now: a moment in its history to go back to.";
                case GERMAN -> "Das Zuhause von " + genie + " so sichern, wie es jetzt ist: ein Stand im Verlauf, zu dem du zurückkehren kannst.";
                case SPANISH -> "Guardar el hogar de " + genie + " tal como está ahora: un momento de su historial al que volver.";
                case JAPANESE -> genie + " のホームを今の状態で保存します。履歴に、あとで戻れる時点が加わります。";
                case CHINESE -> "按当前状态保存 " + genie + " 的主目录：在历史中留下一个可以回到的保存点。";
            };
        }

        public String SAVE_NOW_ELLIPSIS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Save snapshot…";
                    case GERMAN -> "Snapshot sichern…";
                    case SPANISH -> "Guardar instantánea…";
                    case JAPANESE -> "スナップショットを保存…";
                    case CHINESE -> "保存快照…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Save now…";
                case GERMAN -> "Jetzt sichern…";
                case SPANISH -> "Guardar ahora…";
                case JAPANESE -> "今すぐ保存…";
                case CHINESE -> "立即保存…";
            };
        }

        public String SLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop sandbox";
                    case GERMAN -> "Sandbox stoppen";
                    case SPANISH -> "Detener sandbox";
                    case JAPANESE -> "サンドボックスを停止";
                    case CHINESE -> "停止沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Sleep";
                case GERMAN -> "Schlafen legen";
                case SPANISH -> "Dormir";
                case JAPANESE -> "眠らせる";
                case CHINESE -> "休眠";
            };
        }

        public String WAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start sandbox";
                    case GERMAN -> "Sandbox starten";
                    case SPANISH -> "Iniciar sandbox";
                    case JAPANESE -> "サンドボックスを起動";
                    case CHINESE -> "启动沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Wake";
                case GERMAN -> "Wecken";
                case SPANISH -> "Despertar";
                case JAPANESE -> "起こす";
                case CHINESE -> "唤醒";
            };
        }

        public String IS_IN_THE_LAMP_WAKING_IT_STARTS_ITS_SANDBOX(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is stopped. Starting it starts its sandbox, with its home directory as it was left.";
                    case GERMAN -> genie + " ist gestoppt. Beim Starten wird die Sandbox gestartet, mit dem Home-Verzeichnis, wie es verlassen wurde.";
                    case SPANISH -> genie + " está detenido. Al iniciarlo se inicia su sandbox, con su directorio home tal como lo dejó.";
                    case JAPANESE -> genie + " は停止しています。起動するとサンドボックスが立ち上がり、ホームディレクトリは前回のままです。";
                    case CHINESE -> genie + " 已停止。启动它会启动其沙箱，主目录保持离开时的状态。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is in the lamp. Waking it starts its sandbox, with its home as it left it.";
                case GERMAN -> genie + " ist in der Lampe. Wecken startet seine Sandbox, mit seinem Zuhause, wie er es verlassen hat.";
                case SPANISH -> genie + " está en la lámpara. Al despertarlo se inicia su sandbox, con su hogar tal como lo dejó.";
                case JAPANESE -> genie + " はランプの中にいます。起こすとサンドボックスが起動し、ホームは前回のままです。";
                case CHINESE -> genie + " 在神灯里。唤醒它会启动它的沙箱，主目录保持它离开时的样子。";
            };
        }

        public String IS_GOING_BACK_INTO_THE_LAMP_ITS_SANDBOX_IS_STOPPING(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is stopping. Its sandbox is stopping; its home directory is kept as it is.";
                    case GERMAN -> genie + " wird gestoppt. Die Sandbox wird beendet; das Home-Verzeichnis bleibt, wie es ist.";
                    case SPANISH -> genie + " se está deteniendo. Su sandbox se está deteniendo; su directorio home se conserva tal cual.";
                    case JAPANESE -> genie + " を停止しています。サンドボックスを止めていますが、ホームディレクトリはそのまま残ります。";
                    case CHINESE -> genie + " 正在停止。它的沙箱正在停止，主目录会原样保留。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is going back into the lamp. Its sandbox is stopping; its home is kept as it is.";
                case GERMAN -> genie + " kehrt in die Lampe zurück. Seine Sandbox wird beendet; sein Zuhause bleibt, wie es ist.";
                case SPANISH -> genie + " está volviendo a la lámpara. Su sandbox se está deteniendo; su hogar se conserva tal cual.";
                case JAPANESE -> genie + " はランプに戻ろうとしています。サンドボックスを止めていますが、ホームはそのまま残ります。";
                case CHINESE -> genie + " 正在回到神灯里。它的沙箱正在停止，主目录会原样保留。";
            };
        }

        public String IS_WAKING(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is starting…";
                    case GERMAN -> genie + " startet…";
                    case SPANISH -> genie + " se está iniciando…";
                    case JAPANESE -> genie + " を起動しています…";
                    case CHINESE -> genie + " 正在启动…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is waking…";
                case GERMAN -> genie + " wacht auf…";
                case SPANISH -> genie + " se está despertando…";
                case JAPANESE -> genie + " が起きようとしています…";
                case CHINESE -> genie + " 正在醒来…";
            };
        }

        public String DID_NOT_WAKE_ITS_HOME_IS_KEPT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " did not start. Its home directory is kept, so it can try again.";
                    case GERMAN -> genie + " ist nicht gestartet. Das Home-Verzeichnis bleibt erhalten, ein neuer Versuch ist also möglich.";
                    case SPANISH -> genie + " no se inició. Su directorio home se conserva, así que puede volver a intentarlo.";
                    case JAPANESE -> genie + " は起動しませんでした。ホームディレクトリは残っているので、もう一度試せます。";
                    case CHINESE -> genie + " 未能启动。它的主目录仍然保留，可以再试一次。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " did not wake. Its home is kept, so it can try again.";
                case GERMAN -> genie + " ist nicht aufgewacht. Sein Zuhause bleibt erhalten, ein neuer Versuch ist also möglich.";
                case SPANISH -> genie + " no despertó. Su hogar se conserva, así que puede volver a intentarlo.";
                case JAPANESE -> genie + " は起きませんでした。ホームは残っているので、もう一度試せます。";
                case CHINESE -> genie + " 没有醒来。它的主目录仍然保留，可以再试一次。";
            };
        }

        public String END_ITS_SANDBOX_FOR_WHOEVER_LIT_IT_TOO(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop " + genie + "'s sandbox, for whoever started it with `oillamp at` too. Its home directory and this conversation are kept.";
                    case GERMAN -> "Die Sandbox von " + genie + " stoppen, auch für den, der sie mit `oillamp at` gestartet hat. Das Home-Verzeichnis und dieses Gespräch bleiben erhalten.";
                    case SPANISH -> "Detener el sandbox de " + genie + ", también para quien lo inició con `oillamp at`. Su directorio home y esta conversación se conservan.";
                    case JAPANESE -> genie + " のサンドボックスを停止します。`oillamp at` で起動した人にとっても停止します。ホームディレクトリとこの会話は残ります。";
                    case CHINESE -> "停止 " + genie + " 的沙箱，对用 `oillamp at` 启动它的人也同样停止。它的主目录和此对话都会保留。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "End " + genie + "'s sandbox, for whoever lit it with `oillamp at` too. Its home and this conversation are kept.";
                case GERMAN -> "Die Sandbox von " + genie + " beenden, auch für den, der sie mit `oillamp at` entzündet hat. Sein Zuhause und dieses Gespräch bleiben erhalten.";
                case SPANISH -> "Cerrar el sandbox de " + genie + ", también para quien lo encendió con `oillamp at`. Su hogar y esta conversación se conservan.";
                case JAPANESE -> genie + " のサンドボックスを終了します。`oillamp at` で点灯した人にとっても終了します。ホームとこの会話は残ります。";
                case CHINESE -> "结束 " + genie + " 的沙箱，对用 `oillamp at` 点亮它的人也同样结束。它的主目录和此对话都会保留。";
            };
        }

        public String END_ITS_SANDBOX(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop " + genie + "'s sandbox. Its home directory and this conversation are kept.";
                    case GERMAN -> "Die Sandbox von " + genie + " stoppen. Das Home-Verzeichnis und dieses Gespräch bleiben erhalten.";
                    case SPANISH -> "Detener el sandbox de " + genie + ". Su directorio home y esta conversación se conservan.";
                    case JAPANESE -> genie + " のサンドボックスを停止します。ホームディレクトリとこの会話は残ります。";
                    case CHINESE -> "停止 " + genie + " 的沙箱。它的主目录和此对话都会保留。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "End " + genie + "'s sandbox. Its home and this conversation are kept.";
                case GERMAN -> "Die Sandbox von " + genie + " beenden. Sein Zuhause und dieses Gespräch bleiben erhalten.";
                case SPANISH -> "Cerrar el sandbox de " + genie + ". Su hogar y esta conversación se conservan.";
                case JAPANESE -> genie + " のサンドボックスを終了します。ホームとこの会話は残ります。";
                case CHINESE -> "结束 " + genie + " 的沙箱。它的主目录和此对话都会保留。";
            };
        }

        public String WAKING() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Starting…";
                    case GERMAN -> "Wird gestartet…";
                    case SPANISH -> "Iniciando…";
                    case JAPANESE -> "起動しています…";
                    case CHINESE -> "正在启动…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Waking…";
                case GERMAN -> "Wird geweckt…";
                case SPANISH -> "Despertando…";
                case JAPANESE -> "起こしています…";
                case CHINESE -> "正在唤醒…";
            };
        }

        public String FALLING_ASLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stopping…";
                    case GERMAN -> "Wird gestoppt…";
                    case SPANISH -> "Deteniendo…";
                    case JAPANESE -> "停止しています…";
                    case CHINESE -> "正在停止…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Going to sleep…";
                case GERMAN -> "Schläft ein…";
                case SPANISH -> "Durmiéndose…";
                case JAPANESE -> "眠ろうとしています…";
                case CHINESE -> "正在入睡…";
            };
        }

        public String TRY_WAKING_AGAIN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Try starting again";
                    case GERMAN -> "Noch einmal starten";
                    case SPANISH -> "Intentar iniciarlo otra vez";
                    case JAPANESE -> "もう一度起動する";
                    case CHINESE -> "再次尝试启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Try waking again";
                case GERMAN -> "Noch einmal wecken";
                case SPANISH -> "Intentar despertarlo otra vez";
                case JAPANESE -> "もう一度起こす";
                case CHINESE -> "再次尝试唤醒";
            };
        }

        public String FOLDERS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Folders";
                case GERMAN -> "Ordner";
                case SPANISH -> "Carpetas";
                case JAPANESE -> "フォルダー";
                case CHINESE -> "文件夹";
            };
        }

        public String REMOVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove";
                case GERMAN -> "Entfernen";
                case SPANISH -> "Quitar";
                case JAPANESE -> "外す";
                case CHINESE -> "移除";
            };
        }

        public String DELETE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete";
                case GERMAN -> "Löschen";
                case SPANISH -> "Eliminar";
                case JAPANESE -> "削除";
                case CHINESE -> "删除";
            };
        }

        public String REMOVE_FROM_GENIES_ITS_LAMP_WAS_MADE_ELSEWHERE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Remove " + genie + " from Oillamp - GUI. Its lamp was created elsewhere, with `oillamp at`, and stays where it is, as it is, running if it runs. You are asked first.";
                    case GERMAN -> genie + " aus Oillamp - GUI entfernen. Die Lampe wurde anderswo mit `oillamp at` angelegt und bleibt, wo und wie sie ist, und läuft weiter, falls sie läuft. Du wirst vorher gefragt.";
                    case SPANISH -> "Quitar a " + genie + " de Oillamp - GUI. Su lámpara se creó en otro sitio, con `oillamp at`, y se queda donde está, tal como está, y sigue en marcha si lo estaba. Antes se te pregunta.";
                    case JAPANESE -> genie + " を Oillamp - GUI から外します。このランプはほかの場所で `oillamp at` によって作成されたもので、そのまま残り、動いていれば動き続けます。実行前に確認があります。";
                    case CHINESE -> "从 Oillamp - GUI 中移除 " + genie + "。它的灯是在别处用 `oillamp at` 创建的，会原样保留，如果正在运行也会继续运行。操作前会先询问你。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Remove " + genie + " from Genies. Its lamp was made elsewhere, with `oillamp at`, and stays "
                    + "where it is, as it is, running if it runs. You are asked first.";
                case GERMAN -> genie + " aus Genies entfernen. Seine Lampe wurde anderswo mit `oillamp at` angelegt und bleibt, wo und wie sie ist, und läuft weiter, falls sie läuft. Du wirst vorher gefragt.";
                case SPANISH -> "Quitar a " + genie + " de Genies. Su lámpara se creó en otro sitio, con `oillamp at`, y se queda donde está, tal como está, y sigue en marcha si lo estaba. Antes se te pregunta.";
                case JAPANESE -> genie + " を Genies から外します。このランプはほかの場所で `oillamp at` によって作られたもので、そのまま残り、動いていれば動き続けます。実行前に確認があります。";
                case CHINESE -> "从 Genies 中移除 " + genie + "。它的神灯是在别处用 `oillamp at` 创建的，会原样保留，如果正在运行也会继续运行。操作前会先询问你。";
            };
        }

        public String DELETE_FOR_GOOD_YOU_ARE_ASKED_FIRST(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Delete " + genie + " for good: its home directory, everything it made and your conversations with it. You are asked first.";
                    case GERMAN -> genie + " endgültig löschen: das Home-Verzeichnis, alles, was es erstellt hat, und deine Gespräche damit. Du wirst vorher gefragt.";
                    case SPANISH -> "Eliminar a " + genie + " para siempre: su directorio home, todo lo que ha creado y tus conversaciones con él. Antes se te pregunta.";
                    case JAPANESE -> genie + " を完全に削除します。ホームディレクトリ、作ったものすべて、このサンドボックスとの会話が対象です。実行前に確認があります。";
                    case CHINESE -> "永久删除 " + genie + "：包括它的主目录、它创建的一切以及你与它的对话。操作前会先询问你。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Delete " + genie + " for good: its home, everything it made and your "
                    + "conversations with it. You are asked first.";
                case GERMAN -> genie + " endgültig löschen: sein Zuhause, alles, was er gemacht hat, und deine Gespräche mit ihm. Du wirst vorher gefragt.";
                case SPANISH -> "Eliminar a " + genie + " para siempre: su hogar, todo lo que ha creado y tus conversaciones con él. Antes se te pregunta.";
                case JAPANESE -> genie + " を完全に削除します。ホーム、作ったものすべて、このジーニーとの会話が対象です。実行前に確認があります。";
                case CHINESE -> "永久删除 " + genie + "：包括它的主目录、它创建的一切以及你与它的对话。操作前会先询问你。";
            };
        }

        public String REMOVE_FROM_GENIES_ELLIPSIS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Remove from Oillamp - GUI…";
                    case GERMAN -> "Aus Oillamp - GUI entfernen…";
                    case SPANISH -> "Quitar de Oillamp - GUI…";
                    case JAPANESE -> "Oillamp - GUI から外す…";
                    case CHINESE -> "从 Oillamp - GUI 中移除…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove from Genies…";
                case GERMAN -> "Aus Genies entfernen…";
                case SPANISH -> "Quitar de Genies…";
                case JAPANESE -> "Genies から外す…";
                case CHINESE -> "从 Genies 中移除…";
            };
        }

        public String DELETE_GENIE_ELLIPSIS(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete " + genie + "…";
                case GERMAN -> genie + " löschen…";
                case SPANISH -> "Eliminar a " + genie + "…";
                case JAPANESE -> genie + " を削除…";
                case CHINESE -> "删除 " + genie + "…";
            };
        }

        public String THE_FOLDER_OF_ITS_LAMP_IS_GONE(String genie, String folder) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The folder of " + genie + "'s lamp is gone: " + folder + ". Once it is back, " + genie + " can be started again.";
                    case GERMAN -> "Der Ordner der Lampe von " + genie + " ist weg: " + folder + ". Sobald er wieder da ist, kann " + genie + " wieder gestartet werden.";
                    case SPANISH -> "La carpeta de la lámpara de " + genie + " ya no está: " + folder + ". En cuanto vuelva, se podrá iniciar " + genie + " de nuevo.";
                    case JAPANESE -> genie + " のランプのフォルダーが見つかりません: " + folder + "。フォルダーが戻れば、" + genie + " をまた起動できます。";
                    case CHINESE -> genie + " 的灯文件夹不见了：" + folder + "。文件夹恢复后，就可以再次启动 " + genie + "。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The folder of " + genie + "'s lamp is gone: " + folder + ". Once it is back, " + genie + " can be woken again.";
                case GERMAN -> "Der Ordner der Lampe von " + genie + " ist weg: " + folder + ". Sobald er wieder da ist, kann " + genie + " wieder geweckt werden.";
                case SPANISH -> "La carpeta de la lámpara de " + genie + " ya no está: " + folder + ". En cuanto vuelva, se podrá despertar a " + genie + " de nuevo.";
                case JAPANESE -> genie + " のランプのフォルダーが見つかりません: " + folder + "。フォルダーが戻れば、" + genie + " をまた起こせます。";
                case CHINESE -> genie + " 的神灯所在的文件夹不见了：" + folder + "。文件夹恢复后，就可以再次唤醒 " + genie + "。";
            };
        }

        public String BEHIND_THE_SCENES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Diagnostics";
                    case GERMAN -> "Diagnose";
                    case SPANISH -> "Diagnóstico";
                    case JAPANESE -> "診断";
                    case CHINESE -> "诊断";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Behind the scenes";
                case GERMAN -> "Hinter den Kulissen";
                case SPANISH -> "Entre bastidores";
                case JAPANESE -> "舞台裏";
                case CHINESE -> "幕后";
            };
        }

        public String LOOK_INTO_ITS_SANDBOX_YOURSELF_EACH_IN_A_WINDOW_OF_ITS_OWN(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Look into " + genie + "'s sandbox yourself, each in a window of its own, as oillamp's commands do at a terminal.";
                case GERMAN -> "Schau selbst in die Sandbox von " + genie + ", jeweils in einem eigenen Fenster, wie es die oillamp-Befehle im Terminal tun.";
                case SPANISH -> "Mira tú mismo dentro del sandbox de " + genie + ", cada cosa en su propia ventana, como hacen los comandos de oillamp en una terminal.";
                case JAPANESE -> genie + " のサンドボックスを自分でのぞけます。それぞれ独立したウィンドウで開き、ターミナルの oillamp コマンドと同じ働きをします。";
                case CHINESE -> "亲自看看 " + genie + " 的沙箱，每项都在各自的窗口中打开，与终端里的 oillamp 命令相同。";
            };
        }

        public String IS_IN_THE_LAMP_WAKE_IT_TO_LOOK_INTO_ITS_SANDBOX(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is stopped, and its sandbox is not running. Start it to look into it.";
                    case GERMAN -> genie + " ist gestoppt, und die Sandbox läuft nicht. Starte sie, um hineinzuschauen.";
                    case SPANISH -> genie + " está detenido y su sandbox no está en marcha. Inícialo para mirar dentro.";
                    case JAPANESE -> genie + " は停止していて、サンドボックスは動いていません。起動すると中をのぞけます。";
                    case CHINESE -> genie + " 已停止，它的沙箱没有运行。启动后即可查看。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is in the lamp, and its sandbox is not running. Wake it to look into it.";
                case GERMAN -> genie + " ist in der Lampe, und seine Sandbox läuft nicht. Wecke ihn, um hineinzuschauen.";
                case SPANISH -> genie + " está en la lámpara y su sandbox no está en marcha. Despiértalo para mirar dentro.";
                case JAPANESE -> genie + " はランプの中にいて、サンドボックスは動いていません。のぞくには起こしてください。";
                case CHINESE -> genie + " 在神灯里，它的沙箱没有运行。唤醒它才能查看。";
            };
        }

        public String SHELL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Shell";
                case GERMAN -> "Shell";
                case SPANISH -> "Shell";
                case JAPANESE -> "シェル";
                case CHINESE -> "Shell";
            };
        }

        public String DESKTOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Desktop";
                case GERMAN -> "Desktop";
                case SPANISH -> "Escritorio";
                case JAPANESE -> "デスクトップ";
                case CHINESE -> "桌面";
            };
        }

        public String FOLLOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Follow";
                case GERMAN -> "Mitlesen";
                case SPANISH -> "Seguir";
                case JAPANESE -> "フォロー";
                case CHINESE -> "跟随";
            };
        }

        public String A_TERMINAL_WITH_A_SHELL_IN_ITS_SANDBOX(String command) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A terminal with a shell in its sandbox. At a terminal: " + command;
                case GERMAN -> "Ein Terminal mit einer Shell in seiner Sandbox. Im Terminal: " + command;
                case SPANISH -> "Una terminal con un shell en su sandbox. En una terminal: " + command;
                case JAPANESE -> "サンドボックス内のシェルをターミナルで開きます。ターミナルでは: " + command;
                case CHINESE -> "打开一个终端，其中是它沙箱里的 shell。在终端中：" + command;
            };
        }

        public String ITS_DESKTOP_IN_A_VIEWER_WINDOW(String command) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Its desktop in a viewer window of its own. At a terminal: " + command;
                case GERMAN -> "Sein Desktop in einem eigenen Viewer-Fenster. Im Terminal: " + command;
                case SPANISH -> "Su escritorio en una ventana de visor propia. En una terminal: " + command;
                case JAPANESE -> "デスクトップを専用のビューアーウィンドウで開きます。ターミナルでは: " + command;
                case CHINESE -> "在单独的查看器窗口中打开它的桌面。在终端中：" + command;
            };
        }

        public String A_TERMINAL_THAT_SAYS_WHAT_ITS_LAMP_REPORTS(String command) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "A terminal that says what its lamp reports, as it happens. At a terminal: " + command;
                    case GERMAN -> "Ein Terminal, das mitschreibt, was seine Lampe meldet. Im Terminal: " + command;
                    case SPANISH -> "Una terminal que va diciendo lo que informa su lámpara. En una terminal: " + command;
                    case JAPANESE -> "ランプの報告をその場で表示するターミナルを開きます。ターミナルでは: " + command;
                    case CHINESE -> "打开一个终端，实时显示它的灯报告的内容。在终端中：" + command;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "A terminal that says what its lamp reports, as it happens. At a terminal: " + command;
                case GERMAN -> "Ein Terminal, das mitschreibt, was seine Lampe meldet. Im Terminal: " + command;
                case SPANISH -> "Una terminal que va diciendo lo que informa su lámpara. En una terminal: " + command;
                case JAPANESE -> "ランプの報告をその場で表示するターミナルを開きます。ターミナルでは: " + command;
                case CHINESE -> "打开一个终端，实时显示它的神灯报告的内容。在终端中：" + command;
            };
        }

        public String NO_WINDOW_OPENED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "No window opened: " + reason;
                case GERMAN -> "Es hat sich kein Fenster geöffnet: " + reason;
                case SPANISH -> "No se abrió ninguna ventana: " + reason;
                case JAPANESE -> "ウィンドウを開けませんでした: " + reason;
                case CHINESE -> "未能打开窗口：" + reason;
            };
        }
    }

    /// The words of a genie's home on its Actions page, and of linking its folders into the
    /// user's.
    public record HomeFolders(Lang lang) {
        public String UNNAMED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The sandbox";
                    case GERMAN -> "Die Sandbox";
                    case SPANISH -> "El sandbox";
                    case JAPANESE -> "サンドボックス";
                    case CHINESE -> "该沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The genie";
                case GERMAN -> "Der Dschinn";
                case SPANISH -> "El genio";
                case JAPANESE -> "ジーニー";
                case CHINESE -> "精灵";
            };
        }

        public String HAS_NO_HOME_YET(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " has no home directory yet. It gets one when it first starts.";
                    case GERMAN -> genie + " hat noch kein Home-Verzeichnis. Es wird beim ersten Start angelegt.";
                    case SPANISH -> genie + " aún no tiene directorio home. Lo tendrá la primera vez que se inicie.";
                    case JAPANESE -> genie + " にはまだホームディレクトリがありません。初回起動時に作成されます。";
                    case CHINESE -> genie + " 还没有主目录。它第一次启动时会创建一个。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " has no home yet. It gets one as it first wakes.";
                case GERMAN -> genie + " hat noch kein Zuhause. Er bekommt eins, wenn er zum ersten Mal aufwacht.";
                case SPANISH -> genie + " aún no tiene hogar. Lo tendrá la primera vez que despierte.";
                case JAPANESE -> genie + " にはまだホームがありません。初めて起きたときに作られます。";
                case CHINESE -> genie + " 还没有主目录。它第一次醒来时会创建一个。";
            };
        }

        public String ITS_HOME_HAS_NO_FOLDER(String genie, String folder) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + "'s home directory has no folder " + folder + ".";
                    case GERMAN -> genie + "s Home-Verzeichnis hat keinen Ordner " + folder + ".";
                    case SPANISH -> "El directorio home de " + genie + " no tiene la carpeta " + folder + ".";
                    case JAPANESE -> genie + " のホームディレクトリにフォルダー " + folder + " はありません。";
                    case CHINESE -> genie + " 的主目录中没有文件夹 " + folder + "。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + "'s home has no folder " + folder + ".";
                case GERMAN -> genie + "s Zuhause hat keinen Ordner " + folder + ".";
                case SPANISH -> "El hogar de " + genie + " no tiene la carpeta " + folder + ".";
                case JAPANESE -> genie + " のホームにフォルダー " + folder + " はありません。";
                case CHINESE -> genie + " 的家中没有文件夹 " + folder + "。";
            };
        }

        public String ITS_HOME_IS_A_FOLDER_ON_THIS_COMPUTER_LINK_ONE_OF_ITS_FOLDERS_INTO_YOURS(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + "'s home directory is a folder on this computer. Link one of its folders into yours, to find what " + genie + " made in your file manager. A link is no copy: a change on either side is one on both.";
                    case GERMAN -> "Das Home-Verzeichnis von " + genie + " ist ein Ordner auf diesem Rechner. Verknüpfe einen seiner Ordner mit einem von deinen, dann findest du in deinem Dateimanager, was " + genie + " erstellt hat. Eine Verknüpfung ist keine Kopie: Eine Änderung auf der einen Seite gilt für beide.";
                    case SPANISH -> "El directorio home de " + genie + " es una carpeta de este equipo. Enlaza una de sus carpetas en las tuyas para encontrar en tu gestor de archivos lo que ha hecho " + genie + ". Un enlace no es una copia: un cambio en un lado lo es en los dos.";
                    case JAPANESE -> genie + " のホームディレクトリは、このコンピューター上のフォルダーです。そのフォルダーの一つをあなたのフォルダーにリンクすれば、" + genie + " が作ったものをファイルマネージャーで見られます。リンクはコピーではないので、どちらで変更しても両方に反映されます。";
                    case CHINESE -> genie + " 的主目录是这台电脑上的一个文件夹。把其中某个文件夹链接到你的文件夹里，就能在文件管理器中找到 " + genie + " 创建的内容。链接不是副本：在任一侧修改，两边都会同步变化。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    genie + "'s home is a folder on this computer. Link one of its folders into yours, to find what "
                    + genie + " made in your file manager. A link is no copy: a change on either side is one on both.";
                case GERMAN -> "Das Zuhause von " + genie + " ist ein Ordner auf diesem Rechner. Verknüpfe einen seiner Ordner mit einem von deinen, dann findest du in deinem Dateimanager, was " + genie + " gemacht hat. Eine Verknüpfung ist keine Kopie: Eine Änderung auf der einen Seite gilt für beide.";
                case SPANISH -> "El hogar de " + genie + " es una carpeta de este equipo. Enlaza una de sus carpetas en las tuyas para encontrar en tu gestor de archivos lo que ha hecho " + genie + ". Un enlace no es una copia: un cambio en un lado lo es en los dos.";
                case JAPANESE -> genie + " のホームは、このコンピューター上のフォルダーです。そのフォルダーの一つをあなたのフォルダーにリンクすれば、" + genie + " が作ったものをファイルマネージャーで見られます。リンクはコピーではないので、どちらで変更しても両方に反映されます。";
                case CHINESE -> genie + " 的主目录是这台电脑上的一个文件夹。把其中某个文件夹链接到你的文件夹里，就能在文件管理器中找到 " + genie + " 创建的内容。链接不是副本：在任一侧修改，两边都会同步变化。";
            };
        }

        public String ON_THIS_COMPUTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "ON THIS COMPUTER";
                case GERMAN -> "AUF DIESEM RECHNER";
                case SPANISH -> "EN ESTE EQUIPO";
                case JAPANESE -> "このコンピューター上の場所";
                case CHINESE -> "在这台电脑上";
            };
        }

        public String OPEN_IN_YOUR_FILE_MANAGER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Open in your file manager";
                case GERMAN -> "Im Dateimanager öffnen";
                case SPANISH -> "Abrir en tu gestor de archivos";
                case JAPANESE -> "ファイルマネージャーで開く";
                case CHINESE -> "在文件管理器中打开";
            };
        }

        public String THE_LINKS_NAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "THE LINK'S NAME";
                case GERMAN -> "NAME DER VERKNÜPFUNG";
                case SPANISH -> "NOMBRE DEL ENLACE";
                case JAPANESE -> "リンクの名前";
                case CHINESE -> "链接名称";
            };
        }

        public String LINK_INTO(String folder) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Link into " + folder;
                case GERMAN -> "In " + folder + " verknüpfen";
                case SPANISH -> "Enlazar en " + folder;
                case JAPANESE -> folder + " にリンク";
                case CHINESE -> "链接到 " + folder;
            };
        }

        public String LINK_INTO_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Link into…";
                case GERMAN -> "Verknüpfen in…";
                case SPANISH -> "Enlazar en…";
                case JAPANESE -> "リンク先を選択…";
                case CHINESE -> "链接到…";
            };
        }

        public String OR_DRAG_A_FOLDER_FROM_THE_TREE_INTO_YOUR_FILE_MANAGER(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Or drag a folder from the tree into your file manager. Deleting " + genie + " leaves its links behind, leading nowhere.";
                    case GERMAN -> "Oder zieh einen Ordner aus dem Baum in deinen Dateimanager. Wird " + genie + " gelöscht, bleiben seine Verknüpfungen zurück und führen ins Leere.";
                    case SPANISH -> "O arrastra una carpeta del árbol a tu gestor de archivos. Si eliminas a " + genie + ", sus enlaces se quedan, pero ya no llevan a ninguna parte.";
                    case JAPANESE -> "ツリーからフォルダーをファイルマネージャーにドラッグしても構いません。" + genie + " を削除してもリンクは残りますが、リンク先はなくなります。";
                    case CHINESE -> "也可以把树中的文件夹拖到文件管理器里。删除 " + genie + " 后，它的链接仍会留下，但会指向不存在的位置。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Or drag a folder from the tree into your file manager. "
                    + "Deleting " + genie + " leaves its links behind, leading nowhere.";
                case GERMAN -> "Oder zieh einen Ordner aus dem Baum in deinen Dateimanager. Wird " + genie + " gelöscht, bleiben seine Verknüpfungen zurück und führen ins Leere.";
                case SPANISH -> "O arrastra una carpeta del árbol a tu gestor de archivos. Si eliminas a " + genie + ", sus enlaces se quedan, pero ya no llevan a ninguna parte.";
                case JAPANESE -> "ツリーからフォルダーをファイルマネージャーにドラッグしても構いません。" + genie + " を削除してもリンクは残りますが、リンク先はなくなります。";
                case CHINESE -> "也可以把树中的文件夹拖到文件管理器里。删除 " + genie + " 后，它的链接仍会留下，但会指向不存在的位置。";
            };
        }

        public String WHERE_TO_PUT_THE_LINK(String link) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Where to put the link \"" + link + "\"";
                case GERMAN -> "Wohin mit der Verknüpfung „" + link + "“?";
                case SPANISH -> "Dónde poner el enlace «" + link + "»";
                case JAPANESE -> "リンク「" + link + "」の置き場所";
                case CHINESE -> "选择链接“" + link + "”的位置";
            };
        }

        public String LINK_HERE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Link here";
                case GERMAN -> "Hier verknüpfen";
                case SPANISH -> "Enlazar aquí";
                case JAPANESE -> "ここにリンク";
                case CHINESE -> "链接到这里";
            };
        }

        public String LINKED(String at) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Linked: " + at;
                case GERMAN -> "Verknüpft: " + at;
                case SPANISH -> "Enlazado: " + at;
                case JAPANESE -> "リンクしました：" + at;
                case CHINESE -> "已链接：" + at;
            };
        }

        public String IT_WAS_LINKED_ALREADY(String at) {
            return switch (lang.spoken()) {
                case ENGLISH -> "It was linked already: " + at;
                case GERMAN -> "War schon verknüpft: " + at;
                case SPANISH -> "Ya estaba enlazado: " + at;
                case JAPANESE -> "すでにリンクされています：" + at;
                case CHINESE -> "早已链接：" + at;
            };
        }
    }

    /// The words of a genie's Host access page: what it may do on this computer, what guards
    /// each of its requests, its allowlists, and the instructions for the checker.
    public record HostAccessPage(Lang lang) {
        public String THE_HOST_ACCESS_COULD_NOT_BE_READ(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The host access could not be read: " + reason;
                case GERMAN -> "Der Rechnerzugriff ließ sich nicht lesen: " + reason;
                case SPANISH -> "No se pudo leer el acceso al equipo: " + reason;
                case JAPANESE -> "ホストへのアクセスの設定を読み込めませんでした：" + reason;
                case CHINESE -> "无法读取主机访问设置：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_SAVE_IT(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not save it: " + reason;
                case GERMAN -> "oillamp konnte ihn nicht speichern: " + reason;
                case SPANISH -> "oillamp no pudo guardarlo: " + reason;
                case JAPANESE -> "oillamp は保存できませんでした：" + reason;
                case CHINESE -> "oillamp 无法保存：" + reason;
            };
        }

        public String HOST_ACCESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Host access";
                case GERMAN -> "Rechnerzugriff";
                case SPANISH -> "Acceso al equipo";
                case JAPANESE -> "ホストへのアクセス";
                case CHINESE -> "主机访问";
            };
        }

        public String WEB_ACCESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Web access";
                case GERMAN -> "Webzugriff";
                case SPANISH -> "Acceso web";
                case JAPANESE -> "Web へのアクセス";
                case CHINESE -> "网络访问";
            };
        }

        /// The button of the part of the page that shows the host access.
        public String HOST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Host";
                case GERMAN -> "Rechner";
                case SPANISH -> "Equipo";
                case JAPANESE -> "ホスト";
                case CHINESE -> "主机";
            };
        }

        /// The button of the part of the page that shows the web servers.
        public String WEB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Web";
                case GERMAN -> "Web";
                case SPANISH -> "Web";
                case JAPANESE -> "Web";
                case CHINESE -> "网络";
            };
        }

        public String HOST_ACCESS_WHAT_THE_GENIE_MAY_DO_ON_THIS_COMPUTER() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Host access: what the sandbox may do on this computer";
                    case GERMAN -> "Rechnerzugriff: was die Sandbox auf diesem Rechner darf";
                    case SPANISH -> "Acceso al equipo: lo que el sandbox puede hacer en este equipo";
                    case JAPANESE -> "ホストへのアクセス：サンドボックスがこのコンピューターでしてよいこと";
                    case CHINESE -> "主机访问：沙箱在这台电脑上可以做什么";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Host access: what the genie may do on this computer";
                case GERMAN -> "Rechnerzugriff: was der Dschinn auf diesem Rechner darf";
                case SPANISH -> "Acceso al equipo: lo que el genio puede hacer en este equipo";
                case JAPANESE -> "ホストへのアクセス：ジーニーがこのコンピューターでしてよいこと";
                case CHINESE -> "主机访问：精灵在这台电脑上可以做什么";
            };
        }

        public String WEB_ACCESS_WHERE_ITS_SANDBOX_MAY_CONNECT_TO_AND_WHICH_WEB_SERVERS_YOUR_BROWSER_MAY_OPEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Web access: where its sandbox may connect to, and which of its web servers your browser may open";
                case GERMAN -> "Webzugriff: wohin sich seine Sandbox verbinden darf, und welche ihrer Webserver dein Browser öffnen darf";
                case SPANISH -> "Acceso web: adónde puede conectarse su sandbox, y qué servidores web de él puede abrir tu navegador";
                case JAPANESE -> "Web へのアクセス：サンドボックスの接続先と、ブラウザーで開ける Web サーバー";
                case CHINESE -> "网络访问：它的沙盒可以连接到哪里，以及你的浏览器可以打开其中哪些网页服务器";
            };
        }

        /// What a part's button says to a pointer that rests on it, `what`, while the part has
        /// changes the user did not save yet.
        public String NOT_SAVED_YET(String what) {
            return switch (lang.spoken()) {
                case ENGLISH -> what + " (changes not saved yet)";
                case GERMAN -> what + " (Änderungen noch nicht gespeichert)";
                case SPANISH -> what + " (cambios aún sin guardar)";
                case JAPANESE -> what + "（未保存の変更があります）";
                case CHINESE -> what + "（有尚未保存的更改）";
            };
        }

        public String READING_THE_HOST_ACCESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Reading the host access…";
                case GERMAN -> "Lese den Rechnerzugriff…";
                case SPANISH -> "Leyendo el acceso al equipo…";
                case JAPANESE -> "ホストへのアクセス設定を読み込み中…";
                case CHINESE -> "正在读取主机访问设置…";
            };
        }

        public String WAKE_IT_ONCE_FIRST_ITS_SETTINGS_ARE_KEPT_IN_ITS_LAMP(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start " + genie + " once first. Its settings are kept in its lamp, which it gets when it first starts.";
                    case GERMAN -> "Starte " + genie + " zuerst einmal. Seine Einstellungen liegen in seiner Lampe, und die bekommt es beim ersten Start.";
                    case SPANISH -> "Inicia primero a " + genie + " una vez. Sus ajustes se guardan en su lámpara, que recibe la primera vez que se inicia.";
                    case JAPANESE -> "まず一度 " + genie + " を起動してください。設定はランプに保存されますが、ランプは初めて起動したときに作成されます。";
                    case CHINESE -> "请先启动 " + genie + " 一次。它的设置保存在它的灯里，而灯要在它第一次启动时才会创建。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Wake " + genie + " once first. Its settings are kept in its lamp, which it gets as it first wakes.";
                case GERMAN -> "Wecke " + genie + " zuerst einmal. Seine Einstellungen liegen in seiner Lampe, und die bekommt er beim ersten Aufwachen.";
                case SPANISH -> "Despierta primero a " + genie + " una vez. Sus ajustes se guardan en su lámpara, que recibe la primera vez que despierta.";
                case JAPANESE -> "まず一度 " + genie + " を起こしてください。設定はランプに保存されますが、ランプは初めて起きたときに作られます。";
                case CHINESE -> "请先唤醒 " + genie + " 一次。它的设置保存在它的神灯里，而神灯要在它第一次醒来时才会创建。";
            };
        }

        public String SEND_IT_TO_SLEEP_TO_CHANGE_THESE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop " + genie + " to change these. While it is running, it keeps the settings it started with.";
                    case GERMAN -> "Stoppe " + genie + ", um das zu ändern. Solange es läuft, behält es die Einstellungen, mit denen es gestartet ist.";
                    case SPANISH -> "Detén a " + genie + " para cambiar esto. Mientras está en marcha, conserva los ajustes con los que se inició.";
                    case JAPANESE -> "変更するには " + genie + " を停止してください。実行中は、起動時の設定のままです。";
                    case CHINESE -> "要修改这些设置，请先停止 " + genie + "。它在运行时会一直使用启动时的设置。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Send " + genie + " to sleep to change these. While it is awake, it keeps the settings it woke with.";
                case GERMAN -> "Leg " + genie + " schlafen, um das zu ändern. Solange er wach ist, behält er die Einstellungen, mit denen er aufgewacht ist.";
                case SPANISH -> "Duerme a " + genie + " para cambiar esto. Mientras está despierto, conserva los ajustes con los que despertó.";
                case JAPANESE -> "変更するには " + genie + " を眠らせてください。起きている間は、起きたときの設定のままです。";
                case CHINESE -> "要修改这些设置，请先让 " + genie + " 休眠。它醒着时会一直使用醒来时的设置。";
            };
        }

        // ─── what it may do ────────────────────────────────────────────────────────────────

        public String WHAT_MAY_IT_DO_ON_THIS_COMPUTER(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHAT MAY " + genie + " DO ON THIS COMPUTER?";
                case GERMAN -> "WAS DARF " + genie + " AUF DIESEM RECHNER TUN?";
                case SPANISH -> "¿QUÉ PUEDE HACER " + genie + " EN ESTE EQUIPO?";
                case JAPANESE -> genie + " がこのコンピューターでしてよいこと";
                case CHINESE -> genie + " 可以在这台电脑上做什么？";
            };
        }

        public String NOTHING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing";
                case GERMAN -> "Nichts";
                case SPANISH -> "Nada";
                case JAPANESE -> "何もしない";
                case CHINESE -> "什么都不做";
            };
        }

        public String READ() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Read";
                case GERMAN -> "Lesen";
                case SPANISH -> "Leer";
                case JAPANESE -> "読む";
                case CHINESE -> "读取";
            };
        }

        public String READ_AND_CHANGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Read & change";
                case GERMAN -> "Lesen & ändern";
                case SPANISH -> "Leer y cambiar";
                case JAPANESE -> "読む・変更";
                case CHINESE -> "读取和修改";
            };
        }

        public String READ_CHANGE_AND_RUN_COMMANDS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Read, change & run commands";
                case GERMAN -> "Lesen, ändern & Befehle ausführen";
                case SPANISH -> "Leer, cambiar y ejecutar comandos";
                case JAPANESE -> "読む・変更・コマンド実行";
                case CHINESE -> "读取、修改和运行命令";
            };
        }

        public String IT_HAS_NO_TOOLS_TO_REACH_THIS_COMPUTER(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " has no tools to reach this computer. What is below applies once you allow something.";
                case GERMAN -> genie + " hat keine Werkzeuge, um diesen Rechner zu erreichen. Was darunter steht, gilt erst, wenn du etwas erlaubst.";
                case SPANISH -> genie + " no tiene herramientas para llegar a este equipo. Lo de abajo se aplica en cuanto permitas algo.";
                case JAPANESE -> genie + " には、このコンピューターに届く道具がありません。下の設定は、何かを許可したときに効きます。";
                case CHINESE -> genie + " 没有任何访问这台电脑的工具。下面的设置要在你允许某些操作后才会生效。";
            };
        }

        public String IT_MAY_LIST_FOLDERS_READ_FILES_AND_COPY_ONE_INTO_ITS_SANDBOX() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It may list folders and read files, copy a file into its own sandbox, and show you a document.";
                case GERMAN -> "Er darf Ordner auflisten und Dateien lesen, eine Datei in seine Sandbox kopieren und dir ein Dokument zeigen.";
                case SPANISH -> "Puede listar carpetas y leer archivos, copiar un archivo a su propio sandbox y mostrarte un documento.";
                case JAPANESE -> "フォルダーの一覧とファイルの読み取り、ファイルを自分のサンドボックスへコピーすること、文書をあなたに見せることができます。";
                case CHINESE -> "它可以列出文件夹、读取文件、把文件复制到它自己的沙盒里，以及给你打开文档。";
            };
        }

        public String IT_MAY_ALSO_WRITE_AND_EDIT_FILES_COPY_ITS_WORK_OVER_AND_OPEN_A_WEB_PAGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It may also write and edit files, copy a file over to this computer, open a web page and show you a notification.";
                case GERMAN -> "Er darf außerdem Dateien schreiben und bearbeiten, eine Datei auf diesen Rechner kopieren, eine Webseite öffnen und dir eine Benachrichtigung zeigen.";
                case SPANISH -> "También puede escribir y editar archivos, copiar un archivo a este equipo, abrir una página web y mostrarte una notificación.";
                case JAPANESE -> "さらに、ファイルの書き込みと編集、このコンピューターへのファイルのコピー、Web ページを開くこと、通知を出すことができます。";
                case CHINESE -> "它还可以写入和编辑文件、把文件复制到这台电脑、打开网页，以及给你发通知。";
            };
        }

        public String IT_MAY_ALSO_RUN_COMMANDS_WHICH_CAN_DO_ANYTHING_YOU_CAN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It may also run commands, starting in a folder it may change. A command can do anything you can on this computer.";
                case GERMAN -> "Er darf außerdem Befehle ausführen, die in einem Ordner starten, den er ändern darf. Ein Befehl kann auf diesem Rechner alles, was du kannst.";
                case SPANISH -> "También puede ejecutar comandos, que empiezan en una carpeta que puede cambiar. Un comando puede hacer en este equipo todo lo que tú puedes.";
                case JAPANESE -> "さらに、変更してよいフォルダーから始まるコマンドを実行できます。コマンドは、このコンピューターであなたができることを何でもできます。";
                case CHINESE -> "它还可以运行命令，命令从它可以修改的文件夹中开始。一条命令能在这台电脑上做你能做的任何事。";
            };
        }

        // ─── what guards each request ──────────────────────────────────────────────────────

        public String WHAT_GUARDS_EACH_REQUEST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHAT GUARDS EACH REQUEST?";
                case GERMAN -> "WAS PRÜFT JEDE ANFRAGE?";
                case SPANISH -> "¿QUÉ VIGILA CADA PETICIÓN?";
                case JAPANESE -> "各リクエストを確認するもの";
                case CHINESE -> "每个请求由什么把关？";
            };
        }

        public String ALLOWLISTS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Allowlists";
                case GERMAN -> "Ordnerlisten";
                case SPANISH -> "Listas de carpetas";
                case JAPANESE -> "許可リスト";
                case CHINESE -> "允许列表";
            };
        }

        public String ALLOWLISTS_AND_CHECKER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Allowlists + checker";
                case GERMAN -> "Ordnerlisten + Prüfer";
                case SPANISH -> "Listas + revisor";
                case JAPANESE -> "許可リスト＋チェッカー";
                case CHINESE -> "允许列表 + 审核模型";
            };
        }

        public String ALLOWLISTS_CHECKER_AND_YOU() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Allowlists + checker + you";
                case GERMAN -> "Ordnerlisten + Prüfer + du";
                case SPANISH -> "Listas + revisor + tú";
                case JAPANESE -> "許可リスト＋チェッカー＋あなた";
                case CHINESE -> "允许列表 + 审核模型 + 你";
            };
        }

        public String ONLY_THE_ALLOWLISTS_NO_MODEL_JUDGES_AND_NOBODY_ASKS_YOU() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Only the allowlists below: oillamp refuses a path outside them. No model judges a request, and nobody asks you.";
                case GERMAN -> "Nur die Ordnerlisten unten: oillamp lehnt jeden Pfad außerhalb ab. Kein Modell beurteilt eine Anfrage, und niemand fragt dich.";
                case SPANISH -> "Solo las listas de carpetas de abajo: oillamp rechaza una ruta fuera de ellas. Ningún modelo juzga las peticiones y nadie te pregunta.";
                case JAPANESE -> "下の許可リストだけです。リストの外のパスは oillamp が拒否します。リクエストを判断するモデルはなく、あなたへの確認もありません。";
                case CHINESE -> "只有下面的允许列表：列表以外的路径由 oillamp 拒绝。没有模型审核请求，也不会询问你。";
            };
        }

        public String THEN_THE_CHECKER_ANOTHER_AI_MODEL_ALLOWS_OR_REFUSES_EACH_REQUEST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The allowlists first, then the checker: another AI model judges each request against your instructions below, and allows or refuses it.";
                case GERMAN -> "Erst die Ordnerlisten, dann der Prüfer: Ein anderes KI-Modell beurteilt jede Anfrage anhand deiner Anweisungen unten und erlaubt oder verweigert sie.";
                case SPANISH -> "Primero las listas, luego el revisor: otro modelo de IA juzga cada petición según tus instrucciones de abajo, y la permite o la rechaza.";
                case JAPANESE -> "まず許可リスト、次にチェッカーです。別の AI モデルが下の指示に照らして各リクエストを判断し、許可か拒否を決めます。";
                case CHINESE -> "先是允许列表，然后是审核模型：另一个 AI 模型按你在下面写的指示审核每个请求，决定允许还是拒绝。";
            };
        }

        public String THEN_YOU_ABOUT_EVERY_COMMAND_AND_A_PATH_OUTSIDE_THE_ALLOWLISTS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The allowlists, the checker, and then you: about every command, and about a path outside the allowlists, once the checker allowed it. No answer within a minute counts as no.";
                case GERMAN -> "Die Ordnerlisten, der Prüfer und dann du: bei jedem Befehl und bei einem Pfad außerhalb der Ordnerlisten, nachdem der Prüfer ihn erlaubt hat. Kommt binnen einer Minute keine Antwort, gilt das als Nein.";
                case SPANISH -> "Las listas, el revisor y luego tú: por cada comando, y por una ruta fuera de las listas, una vez que el revisor lo permitió. Si no respondes en un minuto, cuenta como un no.";
                case JAPANESE -> "許可リスト、チェッカー、そしてあなたです。すべてのコマンドと、許可リストの外のパスについて、チェッカーが許可したあとであなたに確認します。1 分以内に答えがなければ「いいえ」として扱われます。";
                case CHINESE -> "允许列表、审核模型，然后是你：每条命令，以及允许列表以外的路径，在审核模型允许后都会询问你。一分钟内没有回答就算作拒绝。";
            };
        }

        public String COMMANDS_RUN_UNCHECKED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Commands run unchecked";
                case GERMAN -> "Befehle laufen ungeprüft";
                case SPANISH -> "Los comandos se ejecutan sin revisar";
                case JAPANESE -> "コマンドが確認なしで実行されます";
                case CHINESE -> "命令将不经审核直接运行";
            };
        }

        public String NOTHING_JUDGES_A_COMMAND_AND_NOBODY_ASKS_YOU(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "No model judges a command " + genie + " runs, and nobody asks you. A command can do anything you can, and the allowlists only decide the folder it starts in. Add the checker unless you are sure.";
                case GERMAN -> "Kein Modell beurteilt einen Befehl, den " + genie + " ausführt, und niemand fragt dich. Ein Befehl kann alles, was du kannst, und die Ordnerlisten bestimmen nur, in welchem Ordner er startet. Nimm den Prüfer dazu, wenn du dir nicht sicher bist.";
                case SPANISH -> "Ningún modelo juzga los comandos que ejecuta " + genie + ", y nadie te pregunta. Un comando puede hacer todo lo que tú puedes, y las listas solo deciden la carpeta en la que empieza. Añade el revisor si no estás seguro.";
                case JAPANESE -> genie + " が実行するコマンドを判断するモデルはなく、あなたへの確認もありません。コマンドはあなたができることを何でもでき、許可リストが決めるのは開始するフォルダーだけです。確信がなければチェッカーを加えてください。";
                case CHINESE -> "没有模型审核 " + genie + " 运行的命令，也不会询问你。一条命令能做你能做的任何事，允许列表只决定它从哪个文件夹开始。除非你很确定，否则请加上审核模型。";
            };
        }

        // ─── the allowlists ────────────────────────────────────────────────────────────────

        public String FOLDERS_IT_MAY_READ() {
            return switch (lang.spoken()) {
                case ENGLISH -> "FOLDERS IT MAY READ";
                case GERMAN -> "ORDNER, DIE ER LESEN DARF";
                case SPANISH -> "CARPETAS QUE PUEDE LEER";
                case JAPANESE -> "読み取りを許可するフォルダー";
                case CHINESE -> "允许读取的文件夹";
            };
        }

        public String ITS_READ_ALLOWLIST_ONE_FOLDER_PER_LINE_EACH_WITH_EVERYTHING_BELOW_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Its read allowlist. One folder per line, such as ~/Documents; each includes everything below it.";
                case GERMAN -> "Seine Ordnerliste zum Lesen. Ein Ordner pro Zeile, etwa ~/Dokumente; jeder schließt alles darunter ein.";
                case SPANISH -> "Su lista de carpetas para leer. Una carpeta por línea, como ~/Documentos; cada una incluye todo lo que hay debajo.";
                case JAPANESE -> "読み取りの許可リストです。1 行に 1 フォルダー（例：~/Documents）。各フォルダーは、その下のすべてを含みます。";
                case CHINESE -> "它的读取允许列表。每行一个文件夹，例如 ~/Documents；每个文件夹都包括它下面的所有内容。";
            };
        }

        public String FOLDERS_IT_MAY_READ_AND_CHANGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "FOLDERS IT MAY READ AND CHANGE";
                case GERMAN -> "ORDNER, DIE ER LESEN UND ÄNDERN DARF";
                case SPANISH -> "CARPETAS QUE PUEDE LEER Y CAMBIAR";
                case JAPANESE -> "読み取りと変更を許可するフォルダー";
                case CHINESE -> "允许读取和修改的文件夹";
            };
        }

        public String ITS_CHANGE_ALLOWLIST_COMMANDS_START_IN_THESE_TOO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Its change allowlist, where commands may start too. One folder per line; each includes everything below it.";
                case GERMAN -> "Seine Ordnerliste zum Ändern; hier dürfen auch Befehle starten. Ein Ordner pro Zeile; jeder schließt alles darunter ein.";
                case SPANISH -> "Su lista de carpetas para cambiar, donde también pueden empezar los comandos. Una carpeta por línea; cada una incluye todo lo que hay debajo.";
                case JAPANESE -> "変更の許可リストです。コマンドもここから始められます。1 行に 1 フォルダー。各フォルダーは、その下のすべてを含みます。";
                case CHINESE -> "它的修改允许列表，命令也可以从这里开始。每行一个文件夹；每个文件夹都包括它下面的所有内容。";
            };
        }

        // ─── the instructions for the checker ──────────────────────────────────────────────

        public String INSTRUCTIONS_FOR_THE_CHECKER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "INSTRUCTIONS FOR THE CHECKER";
                case GERMAN -> "ANWEISUNGEN FÜR DEN PRÜFER";
                case SPANISH -> "INSTRUCCIONES PARA EL REVISOR";
                case JAPANESE -> "チェッカーへの指示";
                case CHINESE -> "给审核模型的指示";
            };
        }

        public String THE_CHECKER_IS_ANOTHER_AI_MODEL_OILLAMP_ASKS_IT_ABOUT_EVERY_REQUEST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The checker is another AI model. oillamp asks it about every request, with these instructions, and it allows or refuses. Write anything, such as what must not happen: \"never open my tax returns\".";
                case GERMAN -> "Der Prüfer ist ein anderes KI-Modell. oillamp fragt ihn bei jeder Anfrage, mit diesen Anweisungen, und er erlaubt oder verweigert. Schreib, was du willst, etwa was nicht passieren darf: „öffne nie meine Steuererklärungen“.";
                case SPANISH -> "El revisor es otro modelo de IA. oillamp le pregunta por cada petición, con estas instrucciones, y él la permite o la rechaza. Escribe lo que quieras, como lo que no debe pasar: «nunca abras mis declaraciones de la renta».";
                case JAPANESE -> "チェッカーは別の AI モデルです。oillamp はリクエストのたびにこの指示を添えてチェッカーに尋ね、チェッカーが許可か拒否を決めます。何を書いてもかまいません。例：「確定申告の書類は絶対に開かない」";
                case CHINESE -> "审核模型是另一个 AI 模型。每个请求，oillamp 都会带着这些指示去问它，由它决定允许还是拒绝。想写什么都可以，例如绝不能发生的事：“永远不要打开我的报税文件”。";
            };
        }

        public String UNUSED_WITH_THE_ALLOWLISTS_ALONE_NO_CHECKER_READS_THESE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Unused: with the allowlists alone, no checker reads these. They are kept for when you add it.";
                case GERMAN -> "Ungenutzt: Mit den Ordnerlisten allein liest kein Prüfer diese Anweisungen. Sie bleiben für den Fall, dass du ihn dazunimmst.";
                case SPANISH -> "Sin uso: con las listas solas, ningún revisor las lee. Se guardan para cuando lo añadas.";
                case JAPANESE -> "未使用：許可リストだけのときは、チェッカーはこの指示を読みません。チェッカーを加えたときのために残しておきます。";
                case CHINESE -> "未使用：只用允许列表时，没有审核模型会读这些指示。它们会保留，等你加上审核模型时使用。";
            };
        }

        // ─── which web servers the browser may open ────────────────────────────────────────

        public String WHICH_WEB_SERVERS_IN_ITS_SANDBOX_MAY_YOUR_BROWSER_OPEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHICH WEB SERVERS IN ITS SANDBOX MAY YOUR BROWSER OPEN?";
                case GERMAN -> "WELCHE WEBSERVER IN SEINER SANDBOX DARF DEIN BROWSER ÖFFNEN?";
                case SPANISH -> "¿QUÉ SERVIDORES WEB DE SU SANDBOX PUEDE ABRIR TU NAVEGADOR?";
                case JAPANESE -> "サンドボックス内のどの Web サーバーをブラウザーで開けますか？";
                case CHINESE -> "你的浏览器可以打开它沙盒里的哪些网页服务器？";
            };
        }

        public String NONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "None";
                case GERMAN -> "Keine";
                case SPANISH -> "Ninguno";
                case JAPANESE -> "なし";
                case CHINESE -> "无";
            };
        }

        public String LISTED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Listed";
                case GERMAN -> "Gelistete";
                case SPANISH -> "Listados";
                case JAPANESE -> "一覧のもの";
                case CHINESE -> "列出的";
            };
        }

        public String ASK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ask";
                case GERMAN -> "Fragen";
                case SPANISH -> "Preguntar";
                case JAPANESE -> "確認して";
                case CHINESE -> "询问";
            };
        }

        public String ANY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Any";
                case GERMAN -> "Alle";
                case SPANISH -> "Cualquiera";
                case JAPANESE -> "すべて";
                case CHINESE -> "全部";
            };
        }

        public String YOUR_BROWSER_OPENS_NOTHING_IN_ITS_SANDBOX_WHATEVER_IS_LISTED(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Your browser opens nothing in " + genie + "'s sandbox, whatever is listed below.";
                case GERMAN -> "Dein Browser öffnet nichts in der Sandbox von " + genie + ", egal was unten gelistet ist.";
                case SPANISH -> "Tu navegador no abre nada del sandbox de " + genie + ", aunque haya puertos listados abajo.";
                case JAPANESE -> "下の一覧に何があっても、ブラウザーは " + genie + " のサンドボックス内を何も開けません。";
                case CHINESE -> "无论下面列了什么，你的浏览器都打不开 " + genie + " 沙盒里的任何东西。";
            };
        }

        public String THE_PORTS_LISTED_BELOW_EACH_TIME_IT_WAKES_AND_NO_OTHERS(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The ports listed below, each time " + genie + " starts, and no others.";
                    case GERMAN -> "Die unten gelisteten Ports, jedes Mal wenn " + genie + " startet, und keine anderen.";
                    case SPANISH -> "Los puertos listados abajo, cada vez que " + genie + " se inicia, y ningún otro.";
                    case JAPANESE -> genie + " が起動するたびに、下の一覧のポートだけを開きます。";
                    case CHINESE -> "每次 " + genie + " 启动时，只开放下面列出的端口，不开放其他端口。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The ports listed below, each time " + genie + " wakes, and no others.";
                case GERMAN -> "Die unten gelisteten Ports, jedes Mal wenn " + genie + " aufwacht, und keine anderen.";
                case SPANISH -> "Los puertos listados abajo, cada vez que " + genie + " despierta, y ningún otro.";
                case JAPANESE -> genie + " が起きるたびに、下の一覧のポートだけを開きます。";
                case CHINESE -> "每次 " + genie + " 醒来时，只开放下面列出的端口，不开放其他端口。";
            };
        }

        public String THE_LISTED_PORTS_AND_EACH_WEB_SERVER_IT_STARTS_ONCE_YOU_ALLOW_IT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The listed ports, and each web server " + genie + " starts while running, once you allow it at the top of its pages. No answer within a minute counts as no.";
                    case GERMAN -> "Die gelisteten Ports und jeden Webserver, den " + genie + " im Betrieb startet, sobald du ihn oben auf seinen Seiten erlaubst. Kommt binnen einer Minute keine Antwort, gilt das als Nein.";
                    case SPANISH -> "Los puertos listados y cada servidor web que " + genie + " inicie mientras está en marcha, en cuanto lo permitas arriba en sus páginas. Si no respondes en un minuto, cuenta como un no.";
                    case JAPANESE -> "一覧のポートに加え、" + genie + " が実行中に起動した Web サーバーを、ページ上部であなたが許可したときに開きます。1 分以内に答えがなければ「いいえ」として扱われます。";
                    case CHINESE -> "列出的端口，以及 " + genie + " 运行时启动的每个网页服务器，在你于它页面顶部允许之后开放。一分钟内没有回答就算作拒绝。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The listed ports, and each web server " + genie + " starts while awake, once you allow it at the top of its pages. No answer within a minute counts as no.";
                case GERMAN -> "Die gelisteten Ports und jeden Webserver, den " + genie + " im Wachsein startet, sobald du ihn oben auf seinen Seiten erlaubst. Kommt binnen einer Minute keine Antwort, gilt das als Nein.";
                case SPANISH -> "Los puertos listados y cada servidor web que " + genie + " inicie mientras está despierto, en cuanto lo permitas arriba en sus páginas. Si no respondes en un minuto, cuenta como un no.";
                case JAPANESE -> "一覧のポートに加え、" + genie + " が起きている間に起動した Web サーバーを、ページ上部であなたが許可したときに開きます。1 分以内に答えがなければ「いいえ」として扱われます。";
                case CHINESE -> "列出的端口，以及 " + genie + " 醒着时启动的每个网页服务器，在你于它页面顶部允许之后开放。一分钟内没有回答就算作拒绝。";
            };
        }

        public String THE_LISTED_PORTS_AND_EVERY_WEB_SERVER_IT_STARTS_UNASKED(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The listed ports, and every web server " + genie + " starts while running, unasked. A page it serves runs in your browser, where it can reach your other local web servers.";
                    case GERMAN -> "Die gelisteten Ports und jeden Webserver, den " + genie + " im Betrieb startet, ohne zu fragen. Eine Seite davon läuft in deinem Browser, wo sie deine anderen lokalen Webserver erreichen kann.";
                    case SPANISH -> "Los puertos listados y todo servidor web que " + genie + " inicie mientras está en marcha, sin preguntar. Una página suya se ejecuta en tu navegador, desde donde puede alcanzar tus otros servidores web locales.";
                    case JAPANESE -> "一覧のポートに加え、" + genie + " が実行中に起動したすべての Web サーバーを、確認なしで開きます。そのページはあなたのブラウザーで動き、ほかのローカル Web サーバーにもアクセスできます。";
                    case CHINESE -> "列出的端口，以及 " + genie + " 运行时启动的所有网页服务器，无需询问。它提供的页面在你的浏览器里运行，能访问你本机的其他网页服务器。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The listed ports, and every web server " + genie + " starts while awake, unasked. A page it serves runs in your browser, where it can reach your other local web servers.";
                case GERMAN -> "Die gelisteten Ports und jeden Webserver, den " + genie + " im Wachsein startet, ohne zu fragen. Eine Seite davon läuft in deinem Browser, wo sie deine anderen lokalen Webserver erreichen kann.";
                case SPANISH -> "Los puertos listados y todo servidor web que " + genie + " inicie mientras está despierto, sin preguntar. Una página suya se ejecuta en tu navegador, desde donde puede alcanzar tus otros servidores web locales.";
                case JAPANESE -> "一覧のポートに加え、" + genie + " が起きている間に起動したすべての Web サーバーを、確認なしで開きます。そのページはあなたのブラウザーで動き、ほかのローカル Web サーバーにもアクセスできます。";
                case CHINESE -> "列出的端口，以及 " + genie + " 醒着时启动的所有网页服务器，无需询问。它提供的页面在你的浏览器里运行，能访问你本机的其他网页服务器。";
            };
        }

        public String LISTED_IN_ITS_LAMP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "LISTED IN ITS LAMP";
                    case GERMAN -> "IN SEINER LAMPE GELISTET";
                    case SPANISH -> "LISTADOS EN SU LÁMPARA";
                    case JAPANESE -> "ランプの一覧";
                    case CHINESE -> "灯中列出的";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "LISTED IN ITS LAMP";
                case GERMAN -> "IN SEINER LAMPE GELISTET";
                case SPANISH -> "LISTADOS EN SU LÁMPARA";
                case JAPANESE -> "ランプの一覧";
                case CHINESE -> "神灯中列出的";
            };
        }

        public String EACH_A_NAME_AND_ITS_PORT_IN_THE_SANDBOX_PUBLISHED_EACH_TIME_IT_WAKES(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Each with a name that says what it is for, and its port in the sandbox. Published each time " + genie + " starts, unless None is chosen above.";
                    case GERMAN -> "Jeder mit einem Namen, der sagt, wofür er ist, und seinem Port in der Sandbox. Freigegeben jedes Mal, wenn " + genie + " startet, außer oben ist Keine gewählt.";
                    case SPANISH -> "Cada uno con un nombre que dice para qué es, y su puerto en el sandbox. Se publican cada vez que " + genie + " se inicia, salvo que arriba esté elegido Ninguno.";
                    case JAPANESE -> "それぞれ用途を表す名前と、サンドボックス内のポートです。上で「なし」を選ばない限り、" + genie + " が起動するたびに公開されます。";
                    case CHINESE -> "每个都有一个说明用途的名字，以及它在沙盒里的端口。除非上面选了“无”，每次 " + genie + " 启动都会发布。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Each with a name that says what it is for, and its port in the sandbox. Published each time " + genie + " wakes, unless None is chosen above.";
                case GERMAN -> "Jeder mit einem Namen, der sagt, wofür er ist, und seinem Port in der Sandbox. Freigegeben jedes Mal, wenn " + genie + " aufwacht, außer oben ist Keine gewählt.";
                case SPANISH -> "Cada uno con un nombre que dice para qué es, y su puerto en el sandbox. Se publican cada vez que " + genie + " despierta, salvo que arriba esté elegido Ninguno.";
                case JAPANESE -> "それぞれ用途を表す名前と、サンドボックス内のポートです。上で「なし」を選ばない限り、" + genie + " が起きるたびに公開されます。";
                case CHINESE -> "每个都有一个说明用途的名字，以及它在沙盒里的端口。除非上面选了“无”，每次 " + genie + " 醒来都会发布。";
            };
        }

        public String PUBLISHED_AS_IT_WOKE_EACH_PORT_IN_THE_SANDBOX_AND_THE_LINK_THAT_OPENS_IT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Published as " + genie + " started: each port in the sandbox, and the link that opens it in your browser. They close when it stops.";
                    case GERMAN -> "Freigegeben, als " + genie + " startete: jeder Port in der Sandbox und der Link, der ihn in deinem Browser öffnet. Sie schließen sich, wenn es stoppt.";
                    case SPANISH -> "Publicados cuando " + genie + " se inició: cada puerto del sandbox y el enlace que lo abre en tu navegador. Se cierran cuando se detiene.";
                    case JAPANESE -> genie + " の起動時に公開されました。サンドボックス内の各ポートと、それをブラウザーで開くリンクです。停止すると閉じます。";
                    case CHINESE -> genie + " 启动时已发布：沙盒里的每个端口，以及在你的浏览器中打开它的链接。它停止时会关闭。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Published as " + genie + " woke: each port in the sandbox, and the link that opens it in your browser. They close when it sleeps.";
                case GERMAN -> "Freigegeben, als " + genie + " aufwachte: jeder Port in der Sandbox und der Link, der ihn in deinem Browser öffnet. Sie schließen sich, wenn er schläft.";
                case SPANISH -> "Publicados cuando " + genie + " despertó: cada puerto del sandbox y el enlace que lo abre en tu navegador. Se cierran cuando se duerme.";
                case JAPANESE -> genie + " が起きたときに公開されました。サンドボックス内の各ポートと、それをブラウザーで開くリンクです。眠ると閉じます。";
                case CHINESE -> "" + genie + " 醒来时已发布：沙盒里的每个端口，以及在你的浏览器中打开它的链接。它休眠时会关闭。";
            };
        }

        public String NOTHING_IS_LISTED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing is listed.";
                case GERMAN -> "Nichts gelistet.";
                case SPANISH -> "No hay nada listado.";
                case JAPANESE -> "一覧は空です。";
                case CHINESE -> "没有列出任何端口。";
            };
        }

        public String NOT_PUBLISHED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "not published";
                case GERMAN -> "nicht freigegeben";
                case SPANISH -> "sin publicar";
                case JAPANESE -> "未公開";
                case CHINESE -> "未发布";
            };
        }

        public String NAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Name";
                case GERMAN -> "Name";
                case SPANISH -> "Nombre";
                case JAPANESE -> "名前";
                case CHINESE -> "名称";
            };
        }

        public String WHAT_IT_IS_FOR_SUCH_AS_SITE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What it is for, such as site";
                case GERMAN -> "Wofür er ist, etwa site";
                case SPANISH -> "Para qué es, como site";
                case JAPANESE -> "用途。例：site";
                case CHINESE -> "用途，例如 site";
            };
        }

        public String PORT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Port";
                case GERMAN -> "Port";
                case SPANISH -> "Puerto";
                case JAPANESE -> "ポート";
                case CHINESE -> "端口";
            };
        }

        public String ITS_PORT_IN_THE_SANDBOX_SUCH_AS_8080() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Its port in the sandbox, such as 8080";
                case GERMAN -> "Sein Port in der Sandbox, etwa 8080";
                case SPANISH -> "Su puerto en el sandbox, como 8080";
                case JAPANESE -> "サンドボックス内のポート。例：8080";
                case CHINESE -> "它在沙盒里的端口，例如 8080";
            };
        }

        public String ADD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Add";
                case GERMAN -> "Hinzufügen";
                case SPANISH -> "Añadir";
                case JAPANESE -> "追加";
                case CHINESE -> "添加";
            };
        }

        public String REMOVE_IT_FROM_THE_LIST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove it from the list";
                case GERMAN -> "Von der Liste nehmen";
                case SPANISH -> "Quitarlo de la lista";
                case JAPANESE -> "一覧から外します";
                case CHINESE -> "从列表中移除";
            };
        }

        public String OPENED_THIS_SESSION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "OPENED THIS SESSION";
                case GERMAN -> "IN DIESER SITZUNG GEÖFFNET";
                case SPANISH -> "ABIERTOS EN ESTA SESIÓN";
                case JAPANESE -> "このセッションで開いたもの";
                case CHINESE -> "本次会话中打开的";
            };
        }

        public String WEB_SERVERS_IT_STARTED_SINCE_IT_WOKE_WITH_THE_PROGRAM_SERVING_EACH(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Web servers " + genie + " started since it started, as the choice above allows, with the program serving each. They close when it stops.";
                    case GERMAN -> "Webserver, die " + genie + " seit dem Start gestartet hat, soweit die Wahl oben es erlaubt, jeweils mit dem Programm dahinter. Sie schließen sich, wenn es stoppt.";
                    case SPANISH -> "Servidores web que " + genie + " ha iniciado desde que se inició, según lo permita la opción de arriba, cada uno con el programa que lo sirve. Se cierran cuando se detiene.";
                    case JAPANESE -> genie + " の起動後に起動し、上の設定で開かれた Web サーバーです。それぞれを提供しているプログラムも表示します。停止すると閉じます。";
                    case CHINESE -> genie + " 启动后启动、且上面的设置允许开放的网页服务器，并附上提供它的程序。它停止时会关闭。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Web servers " + genie + " started since it woke, as the choice above allows, with the program serving each. They close when it sleeps.";
                case GERMAN -> "Webserver, die " + genie + " seit dem Aufwachen gestartet hat, soweit die Wahl oben es erlaubt, jeweils mit dem Programm dahinter. Sie schließen sich, wenn er schläft.";
                case SPANISH -> "Servidores web que " + genie + " ha iniciado desde que despertó, según lo permita la opción de arriba, cada uno con el programa que lo sirve. Se cierran cuando se duerme.";
                case JAPANESE -> genie + " が起きてから起動し、上の設定で開かれた Web サーバーです。それぞれを提供しているプログラムも表示します。眠ると閉じます。";
                case CHINESE -> "" + genie + " 醒来后启动、且上面的设置允许开放的网页服务器，并附上提供它的程序。它休眠时会关闭。";
            };
        }

        public String NOTHING_WAS_OPENED_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing was opened yet.";
                case GERMAN -> "Noch nichts geöffnet.";
                case SPANISH -> "Todavía no se ha abierto nada.";
                case JAPANESE -> "まだ何も開かれていません。";
                case CHINESE -> "还没有打开任何端口。";
            };
        }

        // ─── what keeps them from being saved ──────────────────────────────────────────────

        public String IS_NOT_A_FOLDER_WRITE_ONE_STARTING_WITH_A_TILDE_OR_A_SLASH(String line) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + line + "\" is not a folder. Write ~, or a folder starting with ~/ or with /.";
                case GERMAN -> "„" + line + "“ ist kein Ordner. Schreib ~ oder einen Ordner, der mit ~/ oder mit / beginnt.";
                case SPANISH -> "«" + line + "» no es una carpeta. Escribe ~, o una carpeta que empiece por ~/ o por /.";
                case JAPANESE -> "「" + line + "」はフォルダーではありません。~ か、~/ または / で始まるフォルダーを書いてください。";
                case CHINESE -> "“" + line + "”不是文件夹。请写 ~，或以 ~/ 或 / 开头的文件夹。";
            };
        }

        public String HOLDS_A_COLON_WHICH_A_FOLDER_HERE_CANNOT(String line) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + line + "\" holds a colon, which a folder here cannot.";
                case GERMAN -> "„" + line + "“ enthält einen Doppelpunkt, und den darf ein Ordner hier nicht haben.";
                case SPANISH -> "«" + line + "» contiene dos puntos, y aquí una carpeta no puede tenerlos.";
                case JAPANESE -> "「" + line + "」にはコロンが含まれていますが、ここでのフォルダーには使えません。";
                case CHINESE -> "“" + line + "”包含冒号，而这里的文件夹不能包含冒号。";
            };
        }

        public String THE_CHECKER_NEEDS_INSTRUCTIONS_WRITE_THEM_OR_CHOOSE_ALLOWLISTS_ALONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The checker needs instructions to judge by. Write them, or choose the allowlists alone.";
                case GERMAN -> "Der Prüfer braucht Anweisungen, nach denen er urteilt. Schreib sie, oder wähle nur die Ordnerlisten.";
                case SPANISH -> "El revisor necesita instrucciones para juzgar. Escríbelas, o elige solo las listas de carpetas.";
                case JAPANESE -> "チェッカーには判断の基準となる指示が必要です。指示を書くか、許可リストだけを選んでください。";
                case CHINESE -> "审核模型需要指示才能做判断。请写下指示，或者只选允许列表。";
            };
        }

        public String CANNOT_NAME_A_PORT_USE_LOWERCASE_LETTERS_DIGITS_AND_DASHES(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + name + "\" cannot name a port. Use up to 32 lowercase letters, digits and dashes.";
                case GERMAN -> "„" + name + "“ taugt nicht als Name eines Ports. Nimm bis zu 32 Kleinbuchstaben, Ziffern und Bindestriche.";
                case SPANISH -> "«" + name + "» no sirve como nombre de puerto. Usa hasta 32 letras minúsculas, dígitos y guiones.";
                case JAPANESE -> "「" + name + "」はポート名に使えません。小文字の英字・数字・ハイフンを 32 文字までで書いてください。";
                case CHINESE -> "“" + name + "”不能作为端口名称。请使用最多 32 个小写字母、数字和连字符。";
            };
        }

        public String RULE_HAS_NO_NAME_GIVE_IT_ONE(int number) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Rule " + number + " has no name. Give it one: the network log quotes it.";
                case GERMAN -> "Regel " + number + " hat keinen Namen. Gib ihr einen: Das Netzwerkprotokoll nennt ihn.";
                case SPANISH -> "La regla " + number + " no tiene nombre. Ponle uno: el registro de red lo cita.";
                case JAPANESE -> "ルール " + number + " に名前がありません。名前を付けてください。ネットワークの記録に使われます。";
                case CHINESE -> "规则 " + number + " 没有名字。请给它起一个：网络日志会引用它。";
            };
        }

        public String IS_NOT_A_HOST_WRITE_A_NAME_A_STAR_DOT_AND_A_NAME_OR_A_STAR(String line) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + line + "\" is not a host. Write a name such as pypi.org, *. and a name, or *.";
                case GERMAN -> "„" + line + "“ ist kein Host. Schreib einen Namen wie pypi.org, *. und einen Namen, oder *.";
                case SPANISH -> "«" + line + "» no es un host. Escribe un nombre como pypi.org, *. y un nombre, o *.";
                case JAPANESE -> "「" + line + "」はホスト名ではありません。pypi.org のような名前、*. と名前、または * を書いてください。";
                case CHINESE -> "“" + line + "”不是主机。请写一个名字，如 pypi.org，或 *. 加名字，或 *。";
            };
        }

        public String IS_NOT_A_PORT_WRITE_A_NUMBER_OR_A_RANGE(String line) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + line + "\" is not a port. Write a number from 1 to 65535, or a range such as 8000-8100.";
                case GERMAN -> "„" + line + "“ ist kein Port. Schreib eine Zahl von 1 bis 65535 oder einen Bereich wie 8000-8100.";
                case SPANISH -> "«" + line + "» no es un puerto. Escribe un número del 1 al 65535, o un rango como 8000-8100.";
                case JAPANESE -> "「" + line + "」はポートではありません。1〜65535 の数か、8000-8100 のような範囲を書いてください。";
                case CHINESE -> "“" + line + "”不是端口。请写 1 到 65535 之间的数字，或像 8000-8100 这样的范围。";
            };
        }

        public String IS_NOT_A_NETWORK_WRITE_AN_ADDRESS_WITH_ITS_PREFIX(String line) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + line + "\" is not a network. Write an address with its prefix length, such as 10.0.0.0/8.";
                case GERMAN -> "„" + line + "“ ist kein Netz. Schreib eine Adresse mit Präfixlänge, etwa 10.0.0.0/8.";
                case SPANISH -> "«" + line + "» no es una red. Escribe una dirección con su prefijo, como 10.0.0.0/8.";
                case JAPANESE -> "「" + line + "」はネットワークではありません。10.0.0.0/8 のように、プレフィックス長付きのアドレスを書いてください。";
                case CHINESE -> "“" + line + "”不是网络。请写带前缀长度的地址，如 10.0.0.0/8。";
            };
        }

        public String EDIT_ENTRY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Edit";
                case GERMAN -> "Bearbeiten";
                case SPANISH -> "Editar";
                case JAPANESE -> "編集";
                case CHINESE -> "编辑";
            };
        }

        public String TOKEN_FROM_VARIABLE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Token from variable";
                case GERMAN -> "Token aus Variable";
                case SPANISH -> "Token de variable";
                case JAPANESE -> "変数からトークン";
                case CHINESE -> "令牌来自变量";
            };
        }

        public String INTERNET_ACCESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "INTERNET ACCESS WHEN NO RULE MATCHES";
                case GERMAN -> "INTERNETZUGANG OHNE PASSENDE REGEL";
                case SPANISH -> "ACCESO A INTERNET SIN REGLA APLICABLE";
                case JAPANESE -> "ルールに当てはまらない接続";
                case CHINESE -> "无匹配规则时的互联网访问";
            };
        }

        /// What no rule decides: it may go out.
        public String ALLOWED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Allowed";
                case GERMAN -> "Erlaubt";
                case SPANISH -> "Permitido";
                case JAPANESE -> "許可";
                case CHINESE -> "允许";
            };
        }

        /// What no rule decides: it may not go out.
        public String SHUT_OFF() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Denied";
                case GERMAN -> "Verweigert";
                case SPANISH -> "Denegado";
                case JAPANESE -> "拒否";
                case CHINESE -> "拒绝";
            };
        }

        public String ITS_SANDBOX_MAY_REACH_ANY_SITE_THAT_NO_RULE_BELOW_REFUSES(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The sandbox of " + genie + " may reach any site on the internet that no rule below refuses.";
                case GERMAN -> "Die Sandbox von " + genie + " erreicht jede Seite im Internet, die keine Regel unten verweigert.";
                case SPANISH -> "El sandbox de " + genie + " puede llegar a cualquier sitio de internet que ninguna regla de abajo rechace.";
                case JAPANESE -> genie + " のサンドボックスは、下のルールが拒否しないインターネット上のどのサイトにも接続できます。";
                case CHINESE -> "" + genie + " 的沙盒可以访问互联网上任何未被下面规则拒绝的网站。";
            };
        }

        public String ITS_SANDBOX_REACHES_ONLY_WHAT_A_RULE_BELOW_ALLOWS(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The sandbox of " + genie + " reaches nothing on the internet but what a rule below allows. Its model, its MCP servers and the forwards still work: they do not go through the rules.";
                case GERMAN -> "Die Sandbox von " + genie + " erreicht im Internet nur, was eine Regel unten erlaubt. Sein Modell, seine MCP-Server und die Weiterleitungen gehen weiter: Für sie gelten die Regeln nicht.";
                case SPANISH -> "El sandbox de " + genie + " no llega a nada de internet salvo lo que permita una regla de abajo. Su modelo, sus servidores MCP y los reenvíos siguen funcionando: no pasan por las reglas.";
                case JAPANESE -> genie + " のサンドボックスは、下のルールが許可したもの以外、インターネットに接続できません。モデル、MCP サーバー、転送はそのまま使えます。これらはルールを通らないからです。";
                case CHINESE -> "" + genie + " 的沙盒只能访问下面规则允许的内容。它的模型、MCP 服务器和转发仍然可用：它们不经过这些规则。";
            };
        }

        public String RULES_CHECKED_FROM_THE_TOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "RULES, CHECKED FROM THE TOP";
                case GERMAN -> "REGELN, VON OBEN GEPRÜFT";
                case SPANISH -> "REGLAS, DE ARRIBA ABAJO";
                case JAPANESE -> "ルール（上から順に確認）";
                case CHINESE -> "规则（从上往下检查）";
            };
        }

        public String THE_FIRST_RULE_THAT_MATCHES_DECIDES_PUT_EXCEPTIONS_THAT_ALLOW_ABOVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The first rule that matches a connection decides. Put the exceptions that allow above the rules that refuse. Click a rule to change it.";
                case GERMAN -> "Die erste Regel, die auf eine Verbindung passt, entscheidet. Setz Ausnahmen, die erlauben, über die Regeln, die verweigern. Klick eine Regel an, um sie zu ändern.";
                case SPANISH -> "Decide la primera regla que coincide con una conexión. Pon las excepciones que permiten por encima de las reglas que rechazan. Haz clic en una regla para cambiarla.";
                case JAPANESE -> "接続に最初に当てはまったルールが決めます。許可する例外は、拒否するルールより上に置いてください。ルールをクリックすると変更できます。";
                case CHINESE -> "第一条匹配连接的规则说了算。把允许的例外放在拒绝的规则上面。点击一条规则即可修改。";
            };
        }

        public String NO_RULES_THE_CHOICE_ABOVE_DECIDES_EVERY_CONNECTION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "No rules: the choice above decides every connection.";
                case GERMAN -> "Keine Regeln: Die Wahl oben entscheidet über jede Verbindung.";
                case SPANISH -> "Sin reglas: la elección de arriba decide cada conexión.";
                case JAPANESE -> "ルールはありません。すべての接続を上の選択が決めます。";
                case CHINESE -> "没有规则：每个连接都由上面的选择决定。";
            };
        }

        public String NEW_RULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New rule";
                case GERMAN -> "Neue Regel";
                case SPANISH -> "Nueva regla";
                case JAPANESE -> "新しいルール";
                case CHINESE -> "新规则";
            };
        }

        /// A rule's action.
        public String ALLOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Allow";
                case GERMAN -> "Erlauben";
                case SPANISH -> "Permitir";
                case JAPANESE -> "許可";
                case CHINESE -> "允许";
            };
        }

        /// A rule's action.
        public String REFUSE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refuse";
                case GERMAN -> "Verweigern";
                case SPANISH -> "Rechazar";
                case JAPANESE -> "拒否";
                case CHINESE -> "拒绝";
            };
        }

        /// What a rule without hosts, networks and ports matches.
        public String EVERY_CONNECTION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "every connection";
                case GERMAN -> "jede Verbindung";
                case SPANISH -> "cada conexión";
                case JAPANESE -> "すべての接続";
                case CHINESE -> "所有连接";
            };
        }

        public String NO_NAME_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "no name yet";
                case GERMAN -> "noch ohne Namen";
                case SPANISH -> "aún sin nombre";
                case JAPANESE -> "名前なし";
                case CHINESE -> "尚未命名";
            };
        }

        public String RULE_NUMBERED(int number) {
            return switch (lang.spoken()) {
                case ENGLISH -> "RULE " + number;
                case GERMAN -> "REGEL " + number;
                case SPANISH -> "REGLA " + number;
                case JAPANESE -> "ルール " + number;
                case CHINESE -> "规则 " + number;
            };
        }

        public String CHECK_IT_EARLIER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Check it earlier";
                case GERMAN -> "Früher prüfen";
                case SPANISH -> "Comprobarla antes";
                case JAPANESE -> "先に確認する";
                case CHINESE -> "提前检查";
            };
        }

        public String CHECK_IT_LATER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Check it later";
                case GERMAN -> "Später prüfen";
                case SPANISH -> "Comprobarla después";
                case JAPANESE -> "後で確認する";
                case CHINESE -> "推后检查";
            };
        }

        public String REMOVE_THE_RULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove the rule";
                case GERMAN -> "Regel entfernen";
                case SPANISH -> "Quitar la regla";
                case JAPANESE -> "ルールを削除";
                case CHINESE -> "删除规则";
            };
        }

        public String HOSTS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Hosts";
                case GERMAN -> "Hosts";
                case SPANISH -> "Hosts";
                case JAPANESE -> "ホスト";
                case CHINESE -> "主机";
            };
        }

        public String NETWORKS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Networks";
                case GERMAN -> "Netze";
                case SPANISH -> "Redes";
                case JAPANESE -> "ネットワーク";
                case CHINESE -> "网络";
            };
        }

        public String PORTS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ports";
                case GERMAN -> "Ports";
                case SPANISH -> "Puertos";
                case JAPANESE -> "ポート";
                case CHINESE -> "端口";
            };
        }

        public String ONE_PER_LINE_SUCH_AS_PYPI_ORG_OR_STAR_PYTHONHOSTED_ORG() {
            return switch (lang.spoken()) {
                case ENGLISH -> "One per line, such as pypi.org or *.pythonhosted.org";
                case GERMAN -> "Einer pro Zeile, etwa pypi.org oder *.pythonhosted.org";
                case SPANISH -> "Uno por línea, como pypi.org o *.pythonhosted.org";
                case JAPANESE -> "1 行に 1 つ。例：pypi.org、*.pythonhosted.org";
                case CHINESE -> "每行一个，如 pypi.org 或 *.pythonhosted.org";
            };
        }

        public String ONE_PER_LINE_SUCH_AS_10_0_0_0_8() {
            return switch (lang.spoken()) {
                case ENGLISH -> "One per line, such as 10.0.0.0/8";
                case GERMAN -> "Eins pro Zeile, etwa 10.0.0.0/8";
                case SPANISH -> "Una por línea, como 10.0.0.0/8";
                case JAPANESE -> "1 行に 1 つ。例：10.0.0.0/8";
                case CHINESE -> "每行一个，如 10.0.0.0/8";
            };
        }

        public String ONE_PER_LINE_SUCH_AS_443_OR_8000_8100() {
            return switch (lang.spoken()) {
                case ENGLISH -> "One per line, such as 443 or 8000-8100";
                case GERMAN -> "Einer pro Zeile, etwa 443 oder 8000-8100";
                case SPANISH -> "Uno por línea, como 443 o 8000-8100";
                case JAPANESE -> "1 行に 1 つ。例：443、8000-8100";
                case CHINESE -> "每行一个，如 443 或 8000-8100";
            };
        }

        public String A_LIST_LEFT_EMPTY_MATCHES_ANY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A list left empty matches anything; a rule matches a connection that all its lists match.";
                case GERMAN -> "Eine leere Liste passt auf alles; eine Regel passt auf eine Verbindung, auf die alle ihre Listen passen.";
                case SPANISH -> "Una lista vacía coincide con todo; una regla coincide con una conexión que coincide con todas sus listas.";
                case JAPANESE -> "空のリストは何にでも当てはまります。すべてのリストに当てはまる接続に、ルールが当てはまります。";
                case CHINESE -> "空列表匹配一切；一个连接只有匹配规则的所有列表，规则才匹配它。";
            };
        }

        public String FORWARDS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "FORWARDS";
                case GERMAN -> "WEITERLEITUNGEN";
                case SPANISH -> "REENVÍOS";
                case JAPANESE -> "転送";
                case CHINESE -> "转发";
            };
        }

        public String NOTHING_IS_FORWARDED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing is forwarded.";
                case GERMAN -> "Nichts wird weitergeleitet.";
                case SPANISH -> "No se reenvía nada.";
                case JAPANESE -> "転送はありません。";
                case CHINESE -> "没有转发。";
            };
        }

        public String EACH_A_FIXED_WAY_FROM_A_PORT_IN_THE_SANDBOX_TO_ONE_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Each a fixed way from a port in the sandbox to one address this computer reaches, such as a company's model server. The rules above do not apply to them.";
                case GERMAN -> "Jede ein fester Weg von einem Port in der Sandbox zu einer Adresse, die dieser Rechner erreicht, etwa dem Modellserver einer Firma. Die Regeln oben gelten für sie nicht.";
                case SPANISH -> "Cada uno, un camino fijo de un puerto del sandbox a una dirección que este equipo alcanza, como el servidor de modelos de una empresa. Las reglas de arriba no se les aplican.";
                case JAPANESE -> "それぞれ、サンドボックス内のポートから、このコンピューターが届く 1 つのアドレス（会社のモデルサーバーなど）への固定の道です。上のルールは適用されません。";
                case CHINESE -> "每个都是从沙盒里的一个端口到这台电脑能访问的某个地址（如公司的模型服务器）的固定通道。上面的规则不适用于它们。";
            };
        }

        public String TARGET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Target";
                case GERMAN -> "Ziel";
                case SPANISH -> "Destino";
                case JAPANESE -> "転送先";
                case CHINESE -> "目标";
            };
        }

        public String WHERE_IT_LEADS_AS_HOST_AND_PORT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Where it leads, as host:port, such as llm.corp.example.com:8000";
                case GERMAN -> "Wohin sie führt, als Host:Port, etwa llm.corp.example.com:8000";
                case SPANISH -> "Adónde lleva, como host:puerto, por ejemplo llm.corp.example.com:8000";
                case JAPANESE -> "転送先。host:port の形で。例：llm.corp.example.com:8000";
                case CHINESE -> "通往哪里，写成 主机:端口，如 llm.corp.example.com:8000";
            };
        }

        public String WHAT_IT_IS_FOR_SUCH_AS_LLM() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What it is for, such as llm";
                case GERMAN -> "Wofür sie ist, etwa llm";
                case SPANISH -> "Para qué es, como llm";
                case JAPANESE -> "用途。例：llm";
                case CHINESE -> "用途，如 llm";
            };
        }

        public String REMOVE_THE_FORWARD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove the forward";
                case GERMAN -> "Weiterleitung entfernen";
                case SPANISH -> "Quitar el reenvío";
                case JAPANESE -> "転送を削除";
                case CHINESE -> "删除转发";
            };
        }

        public String THE_NETWORK_LOG() {
            return switch (lang.spoken()) {
                case ENGLISH -> "THE NETWORK LOG";
                case GERMAN -> "DAS NETZWERKPROTOKOLL";
                case SPANISH -> "EL REGISTRO DE RED";
                case JAPANESE -> "ネットワークの記録";
                case CHINESE -> "网络日志";
            };
        }

        public String LOG_ALLOWED_CONNECTIONS_TOO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Log allowed connections too";
                case GERMAN -> "Auch erlaubte Verbindungen protokollieren";
                case SPANISH -> "Registrar también las conexiones permitidas";
                case JAPANESE -> "許可した接続も記録する";
                case CHINESE -> "也记录允许的连接";
            };
        }

        public String REPORT_REFUSED_CONNECTIONS_AS_THEY_HAPPEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Report refused connections as they happen";
                case GERMAN -> "Verweigerte Verbindungen sofort melden";
                case SPANISH -> "Avisar de las conexiones rechazadas al momento";
                case JAPANESE -> "拒否した接続をその場で知らせる";
                case CHINESE -> "拒绝连接时立即报告";
            };
        }

        /// Closes the open rule.
        public String DONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Done";
                case GERMAN -> "Fertig";
                case SPANISH -> "Listo";
                case JAPANESE -> "完了";
                case CHINESE -> "完成";
            };
        }

        public String CANNOT_NAME_AN_MCP_SERVER(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + name + "\" cannot name an MCP server. Use up to 32 lowercase letters, digits and dashes, other than oillamp.";
                case GERMAN -> "„" + name + "“ taugt nicht als Name eines MCP-Servers. Nimm bis zu 32 Kleinbuchstaben, Ziffern und Bindestriche, aber nicht oillamp.";
                case SPANISH -> "«" + name + "» no sirve como nombre de un servidor MCP. Usa hasta 32 minúsculas, cifras y guiones, salvo oillamp.";
                case JAPANESE -> "「" + name + "」は MCP サーバーの名前に使えません。oillamp 以外で、小文字・数字・ハイフン 32 文字までにしてください。";
                case CHINESE -> "“" + name + "”不能用作 MCP 服务器的名字。请用最多 32 个小写字母、数字和连字符，且不能是 oillamp。";
            };
        }

        public String TWO_MCP_SERVERS_ARE_CALLED(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Two MCP servers are called \"" + name + "\". Give each a name of its own.";
                case GERMAN -> "Zwei MCP-Server heißen „" + name + "“. Gib jedem einen eigenen Namen.";
                case SPANISH -> "Dos servidores MCP se llaman «" + name + "». Dale a cada uno su propio nombre.";
                case JAPANESE -> "2 つの MCP サーバーが「" + name + "」という名前です。それぞれ別の名前にしてください。";
                case CHINESE -> "有两个 MCP 服务器都叫“" + name + "”。请给每个起不同的名字。";
            };
        }

        public String IS_NOT_AN_MCP_SERVERS_ADDRESS(String url) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + url + "\" is not an MCP server's address. Write one starting with https:// or http://.";
                case GERMAN -> "„" + url + "“ ist keine Adresse eines MCP-Servers. Schreib eine, die mit https:// oder http:// beginnt.";
                case SPANISH -> "«" + url + "» no es la dirección de un servidor MCP. Escribe una que empiece por https:// o http://.";
                case JAPANESE -> "「" + url + "」は MCP サーバーのアドレスではありません。https:// か http:// で始まるアドレスを書いてください。";
                case CHINESE -> "“" + url + "”不是 MCP 服务器的地址。请写以 https:// 或 http:// 开头的地址。";
            };
        }

        public String IS_NOT_THE_NAME_OF_AN_ENVIRONMENT_VARIABLE(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + name + "\" is not the name of an environment variable. Use letters, digits and underscores, such as WIKI_TOKEN.";
                case GERMAN -> "„" + name + "“ ist kein Name einer Umgebungsvariable. Nimm Buchstaben, Ziffern und Unterstriche, etwa WIKI_TOKEN.";
                case SPANISH -> "«" + name + "» no es el nombre de una variable de entorno. Usa letras, cifras y guiones bajos, como WIKI_TOKEN.";
                case JAPANESE -> "「" + name + "」は環境変数の名前ではありません。WIKI_TOKEN のように、英字・数字・アンダースコアを使ってください。";
                case CHINESE -> "“" + name + "”不是环境变量的名字。请用字母、数字和下划线，如 WIKI_TOKEN。";
            };
        }

        public String THE_DESCRIPTION_OF_IS_TOO_LONG(String name) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The description of \"" + name + "\" is too long. Keep it to one line of up to 300 characters.";
                case GERMAN -> "Die Beschreibung von „" + name + "“ ist zu lang. Halte sie bei einer Zeile mit höchstens 300 Zeichen.";
                case SPANISH -> "La descripción de «" + name + "» es demasiado larga. Déjala en una línea de hasta 300 caracteres.";
                case JAPANESE -> "「" + name + "」の説明が長すぎます。1 行、300 文字以内にしてください。";
                case CHINESE -> "“" + name + "”的描述太长了。请保持在一行、300 个字符以内。";
            };
        }

        /// The MCP part's button.
        public String MCP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "MCP";
                case GERMAN -> "MCP";
                case SPANISH -> "MCP";
                case JAPANESE -> "MCP";
                case CHINESE -> "MCP";
            };
        }

        /// The MCP part's title.
        public String MCP_SERVERS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "MCP servers";
                case GERMAN -> "MCP-Server";
                case SPANISH -> "Servidores MCP";
                case JAPANESE -> "MCP サーバー";
                case CHINESE -> "MCP 服务器";
            };
        }

        /// The MCP part's button's tooltip.
        public String MCP_SERVERS_TOOLS_FROM_SERVICES_ELSEWHERE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "MCP servers: tools for the agent from services elsewhere";
                    case GERMAN -> "MCP-Server: Werkzeuge für den Agenten von Diensten anderswo";
                    case SPANISH -> "Servidores MCP: herramientas para el agente de servicios externos";
                    case JAPANESE -> "MCP サーバー：外部サービスからエージェントに渡すツール";
                    case CHINESE -> "MCP 服务器：来自外部服务、供智能体使用的工具";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "MCP servers: tools for the genie from services elsewhere";
                case GERMAN -> "MCP-Server: Werkzeuge für den Dschinn von Diensten anderswo";
                case SPANISH -> "Servidores MCP: herramientas para el genio de servicios externos";
                case JAPANESE -> "MCP サーバー：外部サービスからジーニーに渡すツール";
                case CHINESE -> "MCP 服务器：来自外部服务、供精灵使用的工具";
            };
        }

        public String AN_MCP_SERVER_GIVES_IT_TOOLS(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "An MCP server is a service that gives " + genie + " tools it does not have built in, such as searching your team's wiki. oillamp connects to it from this computer and passes the agent's requests on, so they go out from this computer, not through the sandbox's network rules.";
                case GERMAN -> "Ein MCP-Server ist ein Dienst, der " + genie + " Werkzeuge gibt, die er nicht eingebaut hat, etwa die Suche im Wiki deines Teams. oillamp verbindet sich von diesem Rechner aus mit ihm und reicht die Anfragen des Agenten weiter. Sie gehen also von diesem Rechner aus, nicht durch die Netzwerkregeln der Sandbox.";
                case SPANISH -> "Un servidor MCP es un servicio que da a " + genie + " herramientas que no trae de serie, como buscar en la wiki de tu equipo. oillamp se conecta a él desde este equipo y le pasa las peticiones del agente, así que salen de este equipo, no por las reglas de red del sandbox.";
                case JAPANESE -> "MCP サーバーは、" + genie + " に組み込まれていないツール（チームの Wiki の検索など）を渡すサービスです。oillamp がこのコンピューターから接続し、エージェントのリクエストを中継します。そのためリクエストはサンドボックスのネットワークルールを通らず、このコンピューターから送られます。";
                case CHINESE -> "MCP 服务器是一种服务，为 " + genie + " 提供它本身没有的工具，比如搜索你们团队的 wiki。oillamp 从这台电脑连接它，并转发智能体的请求，所以这些请求从这台电脑发出，不经过沙盒的网络规则。";
            };
        }

        public String ITS_OWN_SERVERS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "ITS OWN SERVERS";
                    case GERMAN -> "SEINE EIGENEN SERVER";
                    case SPANISH -> "SUS PROPIOS SERVIDORES";
                    case JAPANESE -> "このサンドボックスのサーバー";
                    case CHINESE -> "它自己的服务器";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "ITS OWN SERVERS";
                case GERMAN -> "SEINE EIGENEN SERVER";
                case SPANISH -> "SUS PROPIOS SERVIDORES";
                case JAPANESE -> "このジーニーのサーバー";
                case CHINESE -> "它自己的服务器";
            };
        }

        public String NO_MCP_SERVERS_OF_ITS_OWN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "None of its own yet.";
                case GERMAN -> "Noch keine eigenen.";
                case SPANISH -> "Aún ninguno propio.";
                case JAPANESE -> "まだありません。";
                case CHINESE -> "还没有自己的。";
            };
        }

        public String CLICK_A_SERVER_TO_CHANGE_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Kept in its lamp, apart from a pasted token. Click a server to change it.";
                    case GERMAN -> "In seiner Lampe gespeichert, bis auf ein eingefügtes Token. Klick einen Server an, um ihn zu ändern.";
                    case SPANISH -> "Se guardan en su lámpara, salvo un token pegado. Haz clic en un servidor para cambiarlo.";
                    case JAPANESE -> "貼り付けたトークン以外は、ランプに保存されます。サーバーをクリックすると変更できます。";
                    case CHINESE -> "除粘贴的令牌外，都保存在它的灯里。点击一个服务器即可修改。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Kept in its lamp, apart from a pasted token. Click a server to change it.";
                case GERMAN -> "In seiner Lampe gespeichert, bis auf ein eingefügtes Token. Klick einen Server an, um ihn zu ändern.";
                case SPANISH -> "Se guardan en su lámpara, salvo un token pegado. Haz clic en un servidor para cambiarlo.";
                case JAPANESE -> "貼り付けたトークン以外は、ランプに保存されます。サーバーをクリックすると変更できます。";
                case CHINESE -> "除粘贴的令牌外，都保存在它的灯里。点击一个服务器即可修改。";
            };
        }

        public String NEW_SERVER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New server";
                case GERMAN -> "Neuer Server";
                case SPANISH -> "Nuevo servidor";
                case JAPANESE -> "新しいサーバー";
                case CHINESE -> "新服务器";
            };
        }

        public String REMOVE_THE_SERVER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove the server";
                case GERMAN -> "Server entfernen";
                case SPANISH -> "Quitar el servidor";
                case JAPANESE -> "サーバーを削除";
                case CHINESE -> "删除服务器";
            };
        }

        public String NO_NAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "no name yet";
                case GERMAN -> "noch ohne Namen";
                case SPANISH -> "aún sin nombre";
                case JAPANESE -> "名前なし";
                case CHINESE -> "尚未命名";
            };
        }

        public String ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Address";
                case GERMAN -> "Adresse";
                case SPANISH -> "Dirección";
                case JAPANESE -> "アドレス";
                case CHINESE -> "地址";
            };
        }

        public String SUCH_AS_MCP_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Such as https://mcp.example.com/mcp";
                case GERMAN -> "Etwa https://mcp.example.com/mcp";
                case SPANISH -> "Por ejemplo https://mcp.example.com/mcp";
                case JAPANESE -> "例：https://mcp.example.com/mcp";
                case CHINESE -> "如 https://mcp.example.com/mcp";
            };
        }

        public String WHAT_THE_HARNESSES_CALL_IT_SUCH_AS_WIKI() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What the agent calls it, such as wiki";
                case GERMAN -> "Wie der Agent ihn nennt, etwa wiki";
                case SPANISH -> "Cómo lo llama el agente, por ejemplo wiki";
                case JAPANESE -> "エージェントが呼ぶ名前。例：wiki";
                case CHINESE -> "智能体对它的称呼，如 wiki";
            };
        }

        public String DESCRIPTION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Description";
                case GERMAN -> "Beschreibung";
                case SPANISH -> "Descripción";
                case JAPANESE -> "説明";
                case CHINESE -> "描述";
            };
        }

        public String WHAT_IT_OFFERS_IN_A_SENTENCE_FOR_THE_AGENT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What it offers, in a sentence, for the agent; may be empty";
                case GERMAN -> "Was er bietet, in einem Satz, für den Agenten; darf leer bleiben";
                case SPANISH -> "Qué ofrece, en una frase, para el agente; puede quedar vacío";
                case JAPANESE -> "提供するものを 1 文で（エージェント向け）。空でも構いません";
                case CHINESE -> "用一句话向智能体说明它提供什么；可以留空";
            };
        }

        public String TOKEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Token";
                case GERMAN -> "Token";
                case SPANISH -> "Token";
                case JAPANESE -> "トークン";
                case CHINESE -> "令牌";
            };
        }

        public String PASTE_IT_HERE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Pasted here, Oillamp - GUI keeps it in a file only you can read, never in the lamp's file. It wins over the variable.";
                    case GERMAN -> "Hier eingefügt, bewahrt Oillamp - GUI es in einer Datei auf, die nur du lesen kannst, nie in der Datei der Lampe. Es geht der Variable vor.";
                    case SPANISH -> "Pegado aquí, Oillamp - GUI lo guarda en un archivo que solo tú puedes leer, nunca en el archivo de la lámpara. Tiene prioridad sobre la variable.";
                    case JAPANESE -> "ここに貼り付けると、Oillamp - GUI はあなただけが読めるファイルに保存します。ランプのファイルには書きません。変数より優先されます。";
                    case CHINESE -> "粘贴在这里时，Oillamp - GUI 会把它保存在只有你能读的文件里，绝不写进灯的文件。它优先于变量。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Pasted here, Genies keeps it in a file only you can read, never in the lamp's file. It wins over the variable.";
                case GERMAN -> "Hier eingefügt, bewahrt Genies es in einer Datei auf, die nur du lesen kannst, nie in der Datei der Lampe. Es geht der Variable vor.";
                case SPANISH -> "Pegado aquí, Genies lo guarda en un archivo que solo tú puedes leer, nunca en el archivo de la lámpara. Tiene prioridad sobre la variable.";
                case JAPANESE -> "ここに貼り付けると、Genies はあなただけが読めるファイルに保存します。ランプのファイルには書きません。変数より優先されます。";
                case CHINESE -> "粘贴在这里时，Genies 会把它保存在只有你能读的文件里，绝不写进灯的文件。它优先于变量。";
            };
        }

        public String OR_FROM_A_VARIABLE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Or from a variable";
                case GERMAN -> "Oder aus einer Variable";
                case SPANISH -> "O de una variable";
                case JAPANESE -> "または変数から";
                case CHINESE -> "或来自变量";
            };
        }

        public String OILLAMP_READS_THIS_VARIABLE_WHEN_IT_WAKES(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "oillamp reads this variable from its own environment when " + genie + " starts, such as WIKI_TOKEN.";
                    case GERMAN -> "oillamp liest diese Variable aus seiner eigenen Umgebung, wenn " + genie + " startet, etwa WIKI_TOKEN.";
                    case SPANISH -> "oillamp lee esta variable de su propio entorno cuando " + genie + " se inicia, por ejemplo WIKI_TOKEN.";
                    case JAPANESE -> genie + " が起動するとき、oillamp が自分の環境からこの変数を読みます。例：WIKI_TOKEN。";
                    case CHINESE -> genie + " 启动时，oillamp 会从它自己的环境里读取这个变量，如 WIKI_TOKEN。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp reads this variable from its own environment when " + genie + " wakes, such as WIKI_TOKEN.";
                case GERMAN -> "oillamp liest diese Variable aus seiner eigenen Umgebung, wenn " + genie + " aufwacht, etwa WIKI_TOKEN.";
                case SPANISH -> "oillamp lee esta variable de su propio entorno cuando " + genie + " despierta, por ejemplo WIKI_TOKEN.";
                case JAPANESE -> genie + " が起きるとき、oillamp が自分の環境からこの変数を読みます。例：WIKI_TOKEN。";
                case CHINESE -> "" + genie + " 醒来时，oillamp 会从它自己的环境里读取这个变量，如 WIKI_TOKEN。";
            };
        }

        public String SHOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Show";
                case GERMAN -> "Zeigen";
                case SPANISH -> "Mostrar";
                case JAPANESE -> "表示";
                case CHINESE -> "显示";
            };
        }

        public String HIDE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Hide";
                case GERMAN -> "Verbergen";
                case SPANISH -> "Ocultar";
                case JAPANESE -> "隠す";
                case CHINESE -> "隐藏";
            };
        }

        public String TOKEN_PASTED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "token pasted";
                case GERMAN -> "Token eingefügt";
                case SPANISH -> "token pegado";
                case JAPANESE -> "トークン貼り付け済み";
                case CHINESE -> "已粘贴令牌";
            };
        }

        public String TOKEN_FROM(String variable) {
            return switch (lang.spoken()) {
                case ENGLISH -> "token from " + variable;
                case GERMAN -> "Token aus " + variable;
                case SPANISH -> "token de " + variable;
                case JAPANESE -> "トークン：" + variable;
                case CHINESE -> "令牌来自 " + variable;
            };
        }

        public String NO_TOKEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "no token";
                case GERMAN -> "kein Token";
                case SPANISH -> "sin token";
                case JAPANESE -> "トークンなし";
                case CHINESE -> "无令牌";
            };
        }

        public String FOR_ALL_YOUR_LAMPS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "FOR ALL YOUR LAMPS";
                    case GERMAN -> "FÜR ALLE DEINE LAMPEN";
                    case SPANISH -> "PARA TODAS TUS LÁMPARAS";
                    case JAPANESE -> "すべてのランプ用";
                    case CHINESE -> "用于你所有的灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "FOR ALL YOUR LAMPS";
                case GERMAN -> "FÜR ALLE DEINE LAMPEN";
                case SPANISH -> "PARA TODAS TUS LÁMPARAS";
                case JAPANESE -> "すべてのランプ用";
                case CHINESE -> "用于你所有的灯";
            };
        }

        public String FROM_YOUR_OWN_CONFIG_A_SERVER_OF_ITS_OWN_REPLACES_ONE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "From your ~/.config/oillamp/config.toml, which every lamp of yours gets; change them there. A server of its own with the same name replaces one of these.";
                    case GERMAN -> "Aus deiner ~/.config/oillamp/config.toml, die jede deiner Lampen bekommt; ändere sie dort. Ein eigener Server mit demselben Namen ersetzt einen von diesen.";
                    case SPANISH -> "De tu ~/.config/oillamp/config.toml, que reciben todas tus lámparas; cámbialos allí. Un servidor propio con el mismo nombre sustituye a uno de estos.";
                    case JAPANESE -> "~/.config/oillamp/config.toml から。あなたのすべてのランプが使います。変更はそこで行ってください。同じ名前のこのサンドボックスのサーバーが、これらを置き換えます。";
                    case CHINESE -> "来自你的 ~/.config/oillamp/config.toml，你所有的灯都会用到；请在那里修改。它自己的同名服务器会替换其中的一个。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "From your ~/.config/oillamp/config.toml, which every lamp of yours gets; change them there. A server of its own with the same name replaces one of these.";
                case GERMAN -> "Aus deiner ~/.config/oillamp/config.toml, die jede deiner Lampen bekommt; ändere sie dort. Ein eigener Server mit demselben Namen ersetzt einen von diesen.";
                case SPANISH -> "De tu ~/.config/oillamp/config.toml, que reciben todas tus lámparas; cámbialos allí. Un servidor propio con el mismo nombre sustituye a uno de estos.";
                case JAPANESE -> "~/.config/oillamp/config.toml から。あなたのすべてのランプが使います。変更はそこで行ってください。同じ名前のこのジーニーのサーバーが、これらを置き換えます。";
                case CHINESE -> "来自你的 ~/.config/oillamp/config.toml，你所有的灯都会用到；请在那里修改。它自己的同名服务器会替换其中的一个。";
            };
        }

        public String NONE_FOR_ALL_YOUR_LAMPS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "None: your ~/.config/oillamp/config.toml lists no MCP servers.";
                case GERMAN -> "Keine: Deine ~/.config/oillamp/config.toml nennt keine MCP-Server.";
                case SPANISH -> "Ninguno: tu ~/.config/oillamp/config.toml no lista servidores MCP.";
                case JAPANESE -> "ありません。~/.config/oillamp/config.toml に MCP サーバーはありません。";
                case CHINESE -> "没有：你的 ~/.config/oillamp/config.toml 没有列出 MCP 服务器。";
            };
        }

        public String REPLACED_BY_ITS_OWN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "replaced by its own";
                    case GERMAN -> "durch einen eigenen ersetzt";
                    case SPANISH -> "sustituido por uno propio";
                    case JAPANESE -> "このサンドボックスのもので置き換え";
                    case CHINESE -> "被它自己的替换";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "replaced by its own";
                case GERMAN -> "durch einen eigenen ersetzt";
                case SPANISH -> "sustituido por uno propio";
                case JAPANESE -> "このジーニーのもので置き換え";
                case CHINESE -> "被它自己的替换";
            };
        }

        public String IS_NOT_A_PORT_FOR_AG_UI(String port) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + port + "\" is not a port it can listen on. Write a number from 1024 to 65535.";
                case GERMAN -> "„" + port + "“ ist kein Port, auf dem er lauschen kann. Schreib eine Zahl von 1024 bis 65535.";
                case SPANISH -> "«" + port + "» no es un puerto en el que pueda escuchar. Escribe un número del 1024 al 65535.";
                case JAPANESE -> "「" + port + "」は待ち受けに使えるポートではありません。1024〜65535 の数を書いてください。";
                case CHINESE -> "“" + port + "”不是可以监听的端口。请写 1024 到 65535 之间的数字。";
            };
        }

        public String MAKE_A_TOKEN_FIRST_WITHOUT_ONE_NO_CHAT_APP_CAN_SIGN_IN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Make a token first: without one, no chat app can sign in.";
                case GERMAN -> "Erstell zuerst ein Token: Ohne eines kann sich keine Chat-App anmelden.";
                case SPANISH -> "Crea primero un token: sin uno, ninguna app de chat puede entrar.";
                case JAPANESE -> "まずトークンを作ってください。トークンがないと、どのチャットアプリも接続できません。";
                case CHINESE -> "请先生成一个令牌：没有令牌，任何聊天应用都无法登录。";
            };
        }

        public String IS_NOT_A_WEB_PAGES_ORIGIN(String line) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + line + "\" is not a web page's origin. Write one such as https://chat.example.com, without a path.";
                case GERMAN -> "„" + line + "“ ist kein Ursprung einer Webseite. Schreib einen wie https://chat.example.com, ohne Pfad.";
                case SPANISH -> "«" + line + "» no es el origen de una página web. Escribe uno como https://chat.example.com, sin ruta.";
                case JAPANESE -> "「" + line + "」は Web ページのオリジンではありません。https://chat.example.com のように、パスなしで書いてください。";
                case CHINESE -> "“" + line + "”不是网页的来源。请写成 https://chat.example.com 这样，不带路径。";
            };
        }

        public String IS_NOT_A_HOST_NAME(String line) {
            return switch (lang.spoken()) {
                case ENGLISH -> "\"" + line + "\" is not a host name. Write one in lowercase, such as agent.example.com.";
                case GERMAN -> "„" + line + "“ ist kein Hostname. Schreib einen in Kleinbuchstaben, etwa agent.example.com.";
                case SPANISH -> "«" + line + "» no es un nombre de host. Escribe uno en minúsculas, como agent.example.com.";
                case JAPANESE -> "「" + line + "」はホスト名ではありません。agent.example.com のように小文字で書いてください。";
                case CHINESE -> "“" + line + "”不是主机名。请用小写字母写，如 agent.example.com。";
            };
        }

        /// The AG-UI part's button and title.
        public String AG_UI() {
            return switch (lang.spoken()) {
                case ENGLISH -> "AG-UI";
                case GERMAN -> "AG-UI";
                case SPANISH -> "AG-UI";
                case JAPANESE -> "AG-UI";
                case CHINESE -> "AG-UI";
            };
        }

        /// The AG-UI part's button's tooltip.
        public String AG_UI_OTHER_CHAT_APPS_THAT_TALK_TO_THE_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "AG-UI: other chat apps that talk to the agent";
                    case GERMAN -> "AG-UI: andere Chat-Apps, die mit dem Agenten sprechen";
                    case SPANISH -> "AG-UI: otras apps de chat que hablan con el agente";
                    case JAPANESE -> "AG-UI：エージェントと話す他のチャットアプリ";
                    case CHINESE -> "AG-UI：与智能体对话的其他聊天应用";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "AG-UI: other chat apps that talk to the genie";
                case GERMAN -> "AG-UI: andere Chat-Apps, die mit dem Dschinn sprechen";
                case SPANISH -> "AG-UI: otras apps de chat que hablan con el genio";
                case JAPANESE -> "AG-UI：ジーニーと話す他のチャットアプリ";
                case CHINESE -> "AG-UI：与精灵对话的其他聊天应用";
            };
        }

        /// The ACP part's title.
        public String CODE_EDITORS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Code editors";
                case GERMAN -> "Code-Editoren";
                case SPANISH -> "Editores de código";
                case JAPANESE -> "コードエディター";
                case CHINESE -> "代码编辑器";
            };
        }

        /// The ACP part's button.
        public String ACP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "ACP";
                case GERMAN -> "ACP";
                case SPANISH -> "ACP";
                case JAPANESE -> "ACP";
                case CHINESE -> "ACP";
            };
        }

        /// The ACP part's button's tooltip.
        public String ACP_EDITORS_THAT_WORK_WITH_THE_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "ACP: code editors that work with the agent";
                    case GERMAN -> "ACP: Code-Editoren, die mit dem Agenten arbeiten";
                    case SPANISH -> "ACP: editores de código que trabajan con el agente";
                    case JAPANESE -> "ACP：エージェントと作業するコードエディター";
                    case CHINESE -> "ACP：与智能体协作的代码编辑器";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "ACP: code editors that work with the genie";
                case GERMAN -> "ACP: Code-Editoren, die mit dem Dschinn arbeiten";
                case SPANISH -> "ACP: editores de código que trabajan con el genio";
                case JAPANESE -> "ACP：ジーニーと作業するコードエディター";
                case CHINESE -> "ACP：与精灵协作的代码编辑器";
            };
        }

        public String ACP_LETS_EDITORS_WORK_WITH_IT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "With ACP, a code editor on this computer, such as IntelliJ IDEA or Zed, can work with " + genie + " while it is running. Here you decide what an editor may do.";
                    case GERMAN -> "Mit ACP kann ein Code-Editor auf diesem Rechner, etwa IntelliJ IDEA oder Zed, mit " + genie + " arbeiten, solange es läuft. Hier bestimmst du, was ein Editor darf.";
                    case SPANISH -> "Con ACP, un editor de código de este equipo, como IntelliJ IDEA o Zed, puede trabajar con " + genie + " mientras está en marcha. Aquí decides qué puede hacer un editor.";
                    case JAPANESE -> "ACP を使うと、IntelliJ IDEA や Zed など、このコンピューターのコードエディターが、実行中の " + genie + " と作業できます。エディターに何を許すかをここで決めます。";
                    case CHINESE -> "借助 ACP，这台电脑上的代码编辑器（如 IntelliJ IDEA 或 Zed）可以在 " + genie + " 运行时与它协作。在这里决定编辑器可以做什么。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "With ACP, a code editor on this computer, such as IntelliJ IDEA or Zed, can work with " + genie + " while it is awake. Here you decide what an editor may do.";
                case GERMAN -> "Mit ACP kann ein Code-Editor auf diesem Rechner, etwa IntelliJ IDEA oder Zed, mit " + genie + " arbeiten, solange er wach ist. Hier bestimmst du, was ein Editor darf.";
                case SPANISH -> "Con ACP, un editor de código de este equipo, como IntelliJ IDEA o Zed, puede trabajar con " + genie + " mientras está despierto. Aquí decides qué puede hacer un editor.";
                case JAPANESE -> "ACP を使うと、IntelliJ IDEA や Zed など、このコンピューターのコードエディターが、起きている " + genie + " と作業できます。エディターに何を許すかをここで決めます。";
                case CHINESE -> "借助 ACP，这台电脑上的代码编辑器（如 IntelliJ IDEA 或 Zed）可以在 " + genie + " 醒着时与它协作。在这里决定编辑器可以做什么。";
            };
        }

        public String HOW_AN_EDITOR_CONNECTS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "How an editor connects";
                case GERMAN -> "Wie sich ein Editor verbindet";
                case SPANISH -> "Cómo se conecta un editor";
                case JAPANESE -> "エディターの接続方法";
                case CHINESE -> "编辑器如何连接";
            };
        }

        public String THE_EDITOR_STARTS_THIS_COMMAND(String command) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The editor starts this command itself: " + command;
                case GERMAN -> "Der Editor startet diesen Befehl selbst: " + command;
                case SPANISH -> "El editor ejecuta él mismo este comando: " + command;
                case JAPANESE -> "エディターが自分でこのコマンドを実行します：" + command;
                case CHINESE -> "编辑器会自行启动这条命令：" + command;
            };
        }

        public String ADD_IT_TO_THE_EDITOR_AS_A_CUSTOM_AGENT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Add it to the editor as a custom agent, with the full path of the oillamp program.";
                case GERMAN -> "Trag ihn im Editor als eigenen Agenten ein, mit dem vollständigen Pfad des Programms oillamp.";
                case SPANISH -> "Añádelo al editor como agente personalizado, con la ruta completa del programa oillamp.";
                case JAPANESE -> "oillamp プログラムのフルパスを付けて、カスタムエージェントとしてエディターに追加してください。";
                case CHINESE -> "请在编辑器中把它添加为自定义智能体，并写上 oillamp 程序的完整路径。";
            };
        }

        public String THE_EDITOR_MUST_HAVE_ITS_WORKSPACE_OPEN(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The project open in the editor must be the workspace of " + genie + ", or a folder in it. Any other is refused.";
                case GERMAN -> "Das im Editor geöffnete Projekt muss der Arbeitsordner (workspace) von " + genie + " sein oder ein Ordner darin. Jedes andere wird abgelehnt.";
                case SPANISH -> "El proyecto abierto en el editor debe ser el espacio de trabajo (workspace) de " + genie + " o una carpeta dentro de él. Cualquier otro se rechaza.";
                case JAPANESE -> "エディターで開くプロジェクトは、" + genie + " のワークスペース（workspace）か、その中のフォルダーでなければなりません。それ以外は拒否されます。";
                case CHINESE -> "编辑器中打开的项目必须是 " + genie + " 的工作区（workspace）或其中的文件夹，其他项目会被拒绝。";
            };
        }

        public String THERE_IS_NO_PASSWORD_BUT_NO_PORT_EITHER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "There is no password: any program you run on this computer can connect. Nothing on the network can, as it listens on no port.";
                case GERMAN -> "Es gibt kein Passwort: Jedes Programm, das du auf diesem Rechner startest, kann sich verbinden. Aus dem Netzwerk geht es nicht, denn es lauscht auf keinem Port.";
                case SPANISH -> "No hay contraseña: cualquier programa que ejecutes en este equipo puede conectarse. Desde la red no se puede, porque no escucha en ningún puerto.";
                case JAPANESE -> "パスワードはありません。このコンピューターであなたが実行するどのプログラムも接続できます。ポートを開かないため、ネットワークからは接続できません。";
                case CHINESE -> "没有密码：你在这台电脑上运行的任何程序都可以连接。它不监听任何端口，因此无法从网络连接。";
            };
        }

        public String MAY_EDITORS_CONNECT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "MAY EDITORS CONNECT";
                case GERMAN -> "DÜRFEN SICH EDITOREN VERBINDEN";
                case SPANISH -> "PUEDEN CONECTARSE LOS EDITORES";
                case JAPANESE -> "エディターの接続を許可";
                case CHINESE -> "编辑器可以连接吗";
            };
        }

        public String EDITORS_CAN_GIVE_IT_WORK(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Any editor on this computer can give " + genie + " work.";
                case GERMAN -> "Jeder Editor auf diesem Rechner kann " + genie + " Arbeit geben.";
                case SPANISH -> "Cualquier editor de este equipo puede darle trabajo a " + genie + ".";
                case JAPANESE -> "このコンピューターのどのエディターも " + genie + " に作業を頼めます。";
                case CHINESE -> "这台电脑上的任何编辑器都可以给 " + genie + " 派活。";
            };
        }

        public String EVERY_EDITOR_IS_REFUSED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every editor is refused. The other settings here are kept, and count again once editors may connect.";
                case GERMAN -> "Jeder Editor wird abgelehnt. Die übrigen Einstellungen hier bleiben erhalten und gelten wieder, sobald sich Editoren verbinden dürfen.";
                case SPANISH -> "Se rechaza a todos los editores. Los demás ajustes de aquí se conservan y vuelven a contar cuando los editores puedan conectarse.";
                case JAPANESE -> "すべてのエディターを拒否します。ここの他の設定は残り、接続を許可すると再び有効になります。";
                case CHINESE -> "拒绝所有编辑器。这里的其他设置会保留，允许连接后重新生效。";
            };
        }

        public String WHICH_CONVERSATIONS_MAY_THEY_SEE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHICH CONVERSATIONS THEY SEE";
                case GERMAN -> "WELCHE GESPRÄCHE SIE SEHEN";
                case SPANISH -> "QUÉ CONVERSACIONES VEN";
                case JAPANESE -> "見える会話";
                case CHINESE -> "可以看到哪些对话";
            };
        }

        /// The conversations begun over ACP, a part of the switch.
        public String BEGUN_IN_AN_EDITOR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "From editors";
                case GERMAN -> "Aus Editoren";
                case SPANISH -> "De editores";
                case JAPANESE -> "エディターのもの";
                case CHINESE -> "来自编辑器";
            };
        }

        /// Every conversation, a part of the switch.
        public String ALL_CONVERSATIONS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "All";
                case GERMAN -> "Alle";
                case SPANISH -> "Todas";
                case JAPANESE -> "すべて";
                case CHINESE -> "全部";
            };
        }

        public String ONLY_CONVERSATIONS_BEGUN_IN_AN_EDITOR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "They see, open, rename and delete only conversations begun in an editor, whichever it was.";
                case GERMAN -> "Sie sehen, öffnen, benennen und löschen nur Gespräche, die in einem Editor begannen, egal in welchem.";
                case SPANISH -> "Solo ven, abren, renombran y borran las conversaciones empezadas en un editor, sea cual sea.";
                case JAPANESE -> "エディターで始めた会話だけを、どのエディターのものでも、表示、再開、名前の変更、削除できます。";
                case CHINESE -> "只能查看、打开、重命名和删除在编辑器中开始的对话，不论是哪个编辑器。";
            };
        }

        public String ALSO_CONVERSATIONS_BEGUN_ELSEWHERE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "They see, open, rename and delete every conversation, also those begun in this app, at a terminal or in a chat app.";
                case GERMAN -> "Sie sehen, öffnen, benennen und löschen jedes Gespräch, auch solche aus dieser App, einem Terminal oder einer Chat-App.";
                case SPANISH -> "Ven, abren, renombran y borran todas las conversaciones, también las empezadas en esta app, en un terminal o en una app de chat.";
                case JAPANESE -> "このアプリ、ターミナル、チャットアプリで始めたものも含め、すべての会話を表示、再開、名前の変更、削除できます。";
                case CHINESE -> "可以查看、打开、重命名和删除所有对话，包括在本应用、终端或聊天应用中开始的对话。";
            };
        }

        public String MAY_THEY_SEND_PICTURES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "MAY THEY SEND PICTURES";
                case GERMAN -> "DÜRFEN SIE BILDER SENDEN";
                case SPANISH -> "PUEDEN ENVIAR IMÁGENES";
                case JAPANESE -> "画像の送信を許可";
                case CHINESE -> "可以发送图片吗";
            };
        }

        public String PICTURES_REACH_THE_MODEL_SERVICE(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Pictures you add to a message, such as screenshots, reach " + genie + " and its model service.";
                case GERMAN -> "Bilder, die du einer Nachricht beifügst, etwa Bildschirmfotos, gelangen zu " + genie + " und zum Modelldienst.";
                case SPANISH -> "Las imágenes que añades a un mensaje, como capturas de pantalla, llegan a " + genie + " y a su servicio de modelos.";
                case JAPANESE -> "スクリーンショットなど、メッセージに付けた画像は " + genie + " とそのモデルサービスに届きます。";
                case CHINESE -> "你在消息中添加的图片（如截图）会发送给 " + genie + " 及其模型服务。";
            };
        }

        public String A_MESSAGE_WITH_A_PICTURE_IS_REFUSED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A message with a picture is refused.";
                case GERMAN -> "Eine Nachricht mit einem Bild wird abgelehnt.";
                case SPANISH -> "Un mensaje con una imagen se rechaza.";
                case JAPANESE -> "画像を含むメッセージは拒否されます。";
                case CHINESE -> "包含图片的消息会被拒绝。";
            };
        }

        public String MAY_THEY_SEND_THE_CONTENTS_OF_FILES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "MAY THEY SEND FILE CONTENTS";
                case GERMAN -> "DÜRFEN SIE DATEIINHALTE SENDEN";
                case SPANISH -> "PUEDEN ENVIAR EL CONTENIDO DE ARCHIVOS";
                case JAPANESE -> "ファイル内容の送信を許可";
                case CHINESE -> "可以发送文件内容吗";
            };
        }

        public String FILE_CONTENTS_REACH_THE_MODEL_SERVICE(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The editor decides which files it sends, from anywhere on this computer. They reach " + genie + " and its model service.";
                case GERMAN -> "Der Editor entscheidet, welche Dateien er sendet, von überall auf diesem Rechner. Sie gelangen zu " + genie + " und zum Modelldienst.";
                case SPANISH -> "El editor decide qué archivos envía, de cualquier lugar de este equipo. Llegan a " + genie + " y a su servicio de modelos.";
                case JAPANESE -> "どのファイルを送るかは、このコンピューターのどこにあるものでも、エディターが決めます。内容は " + genie + " とそのモデルサービスに届きます。";
                case CHINESE -> "由编辑器决定发送哪些文件，它们可以来自这台电脑的任何位置，并会发送给 " + genie + " 及其模型服务。";
            };
        }

        public String ONLY_LINKS_TO_FILES_ARE_TAKEN(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A message with a file's contents is refused. A link to a file is still taken, and " + genie + " reads the file itself if it is in its sandbox.";
                case GERMAN -> "Eine Nachricht mit Dateiinhalten wird abgelehnt. Ein Link auf eine Datei geht weiterhin, und " + genie + " liest die Datei selbst, wenn sie in der Sandbox liegt.";
                case SPANISH -> "Un mensaje con el contenido de un archivo se rechaza. Un enlace a un archivo sí se acepta, y " + genie + " lee el archivo por su cuenta si está en su sandbox.";
                case JAPANESE -> "ファイルの内容を含むメッセージは拒否されます。ファイルへのリンクは使え、サンドボックス内にあれば " + genie + " が自分で読みます。";
                case CHINESE -> "包含文件内容的消息会被拒绝。文件链接仍可使用，如果文件在沙箱中，" + genie + " 会自行读取。";
            };
        }

        public String MAY_THEY_ASK_YOU_ABOUT_HOST_ACCESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "MAY THEY ASK YOU ABOUT HOST ACCESS";
                case GERMAN -> "DÜRFEN SIE DICH ZUM RECHNERZUGRIFF FRAGEN";
                case SPANISH -> "PUEDEN PREGUNTARTE POR EL ACCESO AL EQUIPO";
                case JAPANESE -> "ホストアクセスの確認を許可";
                case CHINESE -> "可以就主机访问询问你吗";
            };
        }

        public String THE_EDITOR_ASKS_YOU_TOO(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "When " + genie + " asks to do something on this computer while working for an editor, you can allow it there too. Choose No if your editor answers such questions by itself.";
                case GERMAN -> "Wenn " + genie + " bei der Arbeit für einen Editor etwas auf diesem Rechner tun möchte, kannst du es auch dort erlauben. Wähle Nein, wenn dein Editor solche Fragen selbst beantwortet.";
                case SPANISH -> "Cuando " + genie + " pide hacer algo en este equipo mientras trabaja para un editor, también puedes permitirlo allí. Elige No si tu editor responde solo a esas preguntas.";
                case JAPANESE -> "エディターのために作業中の " + genie + " がこのコンピューターで何かしたいとき、エディターでも許可できます。エディターがこうした確認に自動で答える場合は「いいえ」を選んでください。";
                case CHINESE -> "当 " + genie + " 为编辑器工作时请求在这台电脑上执行操作，你也可以在编辑器中允许。如果你的编辑器会自动回答这类问题，请选“否”。";
            };
        }

        public String THE_EDITOR_NEVER_ASKS_YOU(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Only this app asks you when " + genie + " wants to do something on this computer.";
                case GERMAN -> "Nur diese App fragt dich, wenn " + genie + " etwas auf diesem Rechner tun möchte.";
                case SPANISH -> "Solo esta app te pregunta cuando " + genie + " quiere hacer algo en este equipo.";
                case JAPANESE -> genie + " がこのコンピューターで何かしたいとき、確認するのはこのアプリだけです。";
                case CHINESE -> genie + " 想在这台电脑上执行操作时，只有本应用会询问你。";
            };
        }

        public String MCP_SERVERS_THEY_MAY_BRING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "MCP SERVERS THEY MAY BRING";
                case GERMAN -> "MCP-SERVER, DIE SIE MITBRINGEN DÜRFEN";
                case SPANISH -> "SERVIDORES MCP QUE PUEDEN APORTAR";
                case JAPANESE -> "エディターが持ち込める MCP サーバー";
                case CHINESE -> "编辑器可以带来哪些 MCP 服务器";
            };
        }

        public String AN_EDITOR_CAN_BRING_TOOLS_NAME_THE_SERVERS_IT_MAY_USE(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "An editor can bring tools of its own, such as a search through the open project. Name the MCP servers whose tools " + genie + " may use, one per line, such as jetbrains_air_ide. Any other is left out, and the chat in the editor says so.";
                case GERMAN -> "Ein Editor kann eigene Werkzeuge mitbringen, etwa eine Suche im geöffneten Projekt. Nenne die MCP-Server, deren Werkzeuge " + genie + " nutzen darf, einen pro Zeile, etwa jetbrains_air_ide. Jeder andere bleibt außen vor, und der Chat im Editor sagt es.";
                case SPANISH -> "Un editor puede aportar herramientas propias, como una búsqueda en el proyecto abierto. Nombra los servidores MCP cuyas herramientas puede usar " + genie + ", uno por línea, como jetbrains_air_ide. Cualquier otro queda fuera, y el chat del editor lo dice.";
                case JAPANESE -> "エディターは、開いているプロジェクトの検索など、独自のツールを持ち込めます。" + genie + " が使ってよい MCP サーバーの名前を、jetbrains_air_ide のように 1 行に 1 つ書いてください。それ以外は使われず、エディターのチャットにその旨が出ます。";
                case CHINESE -> "编辑器可以带来自己的工具，例如在打开的项目中搜索。请写下 " + genie + " 可以使用其工具的 MCP 服务器名称，每行一个，如 jetbrains_air_ide。其他服务器不会被使用，编辑器的聊天中会说明。";
            };
        }

        public String THESE_SERVERS_RUN_OUTSIDE_THE_SANDBOX() {
            return switch (lang.spoken()) {
                case ENGLISH -> "These run outside the sandbox";
                case GERMAN -> "Diese laufen außerhalb der Sandbox";
                case SPANISH -> "Estos se ejecutan fuera del sandbox";
                case JAPANESE -> "サンドボックスの外で動きます";
                case CHINESE -> "它们在沙箱之外运行";
            };
        }

        public String IT_CAN_USE_ALL_THEIR_TOOLS_AND_NOBODY_ASKS_YOU(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " can use all their tools on this computer, with your rights. No network rule and no guard of the host access applies, and nobody asks you first.";
                case GERMAN -> genie + " kann alle ihre Werkzeuge auf diesem Rechner nutzen, mit deinen Rechten. Keine Netzwerkregel und keine Prüfung des Rechnerzugriffs gilt, und niemand fragt dich vorher.";
                case SPANISH -> genie + " puede usar todas sus herramientas en este equipo, con tus permisos. No se aplica ninguna regla de red ni ningún control del acceso al equipo, y nadie te pregunta antes.";
                case JAPANESE -> genie + " は、このコンピューター上であなたの権限で、これらのツールをすべて使えます。ネットワークのルールもホストアクセスの保護も適用されず、事前の確認もありません。";
                case CHINESE -> genie + " 可以在这台电脑上以你的权限使用它们的所有工具。网络规则和主机访问的保护都不适用，也不会事先询问你。";
            };
        }

        /// The model part's button and title.
        public String MODEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Model";
                case GERMAN -> "Modell";
                case SPANISH -> "Modelo";
                case JAPANESE -> "モデル";
                case CHINESE -> "模型";
            };
        }

        /// The model part's button's tooltip.
        public String MODEL_WHICH_MODEL_THE_GENIE_ANSWERS_WITH() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Model: which model the agent answers with";
                    case GERMAN -> "Modell: mit welchem Modell der Agent antwortet";
                    case SPANISH -> "Modelo: con qué modelo responde el agente";
                    case JAPANESE -> "モデル：エージェントが応答に使うモデル";
                    case CHINESE -> "模型：智能体用哪个模型回答";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Model: which model the genie answers with";
                case GERMAN -> "Modell: mit welchem Modell der Dschinn antwortet";
                case SPANISH -> "Modelo: con qué modelo responde el genio";
                case JAPANESE -> "モデル：ジーニーが応答に使うモデル";
                case CHINESE -> "模型：精灵用哪个模型回答";
            };
        }

        public String AG_UI_LETS_OTHER_CHAT_APPS_TALK_TO_IT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "AG-UI lets other chat apps, such as one on your phone, talk to " + genie + " while it is running. Whoever has one of its tokens can do whatever " + genie + " can, host access included.";
                    case GERMAN -> "Mit AG-UI können andere Chat-Apps, etwa eine auf deinem Handy, mit " + genie + " sprechen, solange es läuft. Wer eines seiner Tokens hat, kann alles, was " + genie + " kann, auch auf diesem Rechner.";
                    case SPANISH -> "AG-UI permite que otras apps de chat, como una en tu móvil, hablen con " + genie + " mientras está en marcha. Quien tenga uno de sus tokens puede hacer todo lo que " + genie + " puede, acceso al equipo incluido.";
                    case JAPANESE -> "AG-UI を使うと、スマートフォンのアプリなど他のチャットアプリが、実行中の " + genie + " と話せます。トークンを持つ人は、このコンピューターへのアクセスを含め、" + genie + " にできることをすべてできます。";
                    case CHINESE -> "借助 AG-UI，其他聊天应用（比如手机上的应用）可以在 " + genie + " 运行时与它对话。持有它的令牌的人可以做 " + genie + " 能做的一切，包括主机访问。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "AG-UI lets other chat apps, such as one on your phone, talk to " + genie + " while it is awake. Whoever has one of its tokens can do whatever " + genie + " can, host access included.";
                case GERMAN -> "Mit AG-UI können andere Chat-Apps, etwa eine auf deinem Handy, mit " + genie + " sprechen, solange er wach ist. Wer eines seiner Tokens hat, kann alles, was " + genie + " kann, auch auf diesem Rechner.";
                case SPANISH -> "AG-UI permite que otras apps de chat, como una en tu móvil, hablen con " + genie + " mientras está despierto. Quien tenga uno de sus tokens puede hacer todo lo que " + genie + " puede, acceso al equipo incluido.";
                case JAPANESE -> "AG-UI を使うと、スマートフォンのアプリなど他のチャットアプリが、起きている " + genie + " と話せます。トークンを持つ人は、このコンピューターへのアクセスを含め、" + genie + " にできることをすべてできます。";
                case CHINESE -> "借助 AG-UI，其他聊天应用（比如手机上的应用）可以在 " + genie + " 醒着时与它对话。持有它的令牌的人可以做 " + genie + " 能做的一切，包括主机访问。";
            };
        }

        public String WHO_MAY_TALK_TO_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHO MAY TALK TO IT";
                case GERMAN -> "WER MIT IHM SPRECHEN DARF";
                case SPANISH -> "QUIÉN PUEDE HABLAR CON ÉL";
                case JAPANESE -> "話せる相手";
                case CHINESE -> "谁可以与它对话";
            };
        }

        public String OFF() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Off";
                case GERMAN -> "Aus";
                case SPANISH -> "Apagado";
                case JAPANESE -> "オフ";
                case CHINESE -> "关闭";
            };
        }

        public String ON_THIS_COMPUTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "This computer";
                case GERMAN -> "Dieser Rechner";
                case SPANISH -> "Este equipo";
                case JAPANESE -> "このコンピューター";
                case CHINESE -> "这台电脑";
            };
        }

        public String OPEN_TO_OTHER_MACHINES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Other machines";
                case GERMAN -> "Andere Rechner";
                case SPANISH -> "Otros equipos";
                case JAPANESE -> "他のマシン";
                case CHINESE -> "其他机器";
            };
        }

        public String FROM_ANYWHERE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Anywhere";
                case GERMAN -> "Überall";
                case SPANISH -> "Donde sea";
                case JAPANESE -> "どこからでも";
                case CHINESE -> "随处";
            };
        }

        public String YOUR_DEVICES_REACH_IT_FROM_ANYWHERE(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Your phone and your other devices reach " + genie + " from anywhere, through Iroh with Tor as fallback: no domain, no router to set up. Only a device with one of its tokens gets in.";
                case GERMAN -> "Dein Handy und deine anderen Geräte erreichen " + genie + " von überall, über Iroh mit Tor als Rückfall: ohne Domain, ohne Einstellungen am Router. Nur ein Gerät mit einem seiner Tokens kommt hinein.";
                case SPANISH -> "Tu móvil y tus otros dispositivos llegan a " + genie + " desde cualquier lugar, mediante Iroh con Tor como alternativa: sin dominio y sin configurar el router. Solo entra un dispositivo con uno de sus tokens.";
                case JAPANESE -> "スマートフォンや他のデバイスが、Iroh を使い、Tor を予備としてどこからでも " + genie + " に届きます。ドメインもルーターの設定も要りません。入れるのは、そのトークンを持つデバイスだけです。";
                case CHINESE -> "你的手机和其他设备通过 Iroh 并以防万一的 Tor，从任何地方访问 " + genie + "：无需域名，也无需设置路由器。只有持有其令牌的设备才能进入。";
            };
        }

        public String FROM_ANYWHERE_IROH_PASSES_IT_ON() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "From anywhere: it listens on this computer only, and Iroh passes on what your devices send it, with Tor as fallback. Its address is a key the lamp makes when you save this, and keeps.";
                    case GERMAN -> "Von überall: Er lauscht nur auf diesem Rechner, und Iroh reicht weiter, was deine Geräte ihm schicken, mit Tor als Rückfall. Seine Adresse ist ein Schlüssel, den die Lampe beim Speichern davon erzeugt und behält.";
                    case SPANISH -> "Desde cualquier lugar: escucha solo en este equipo, e Iroh le pasa lo que tus dispositivos le envían, con Tor como alternativa. Su dirección es una clave que la lámpara crea al guardar esto, y conserva.";
                    case JAPANESE -> "どこからでも：このコンピューター上でのみ待ち受け、Iroh がデバイスから送られたものを中継し、Tor を予備として使います。アドレスは、これを保存したときにランプが作り、保ち続ける鍵です。";
                    case CHINESE -> "随处可达：它只在这台计算机上监听，由 Iroh 转交你的设备发来的内容，并以 Tor 作为后备。它的地址是一把密钥，由灯在你保存此设置时生成并一直保留。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "From anywhere: it listens on this computer only, and Iroh passes on what your devices send it, with Tor as fallback. Its address is a key the lamp makes when you save this, and keeps.";
                case GERMAN -> "Von überall: Er lauscht nur auf diesem Rechner, und Iroh reicht weiter, was deine Geräte ihm schicken, mit Tor als Rückfall. Seine Adresse ist ein Schlüssel, den die Lampe beim Speichern davon erzeugt und behält.";
                case SPANISH -> "Desde cualquier lugar: escucha solo en este equipo, e Iroh le pasa lo que tus dispositivos le envían, con Tor como alternativa. Su dirección es una clave que la lámpara crea al guardar esto, y conserva.";
                case JAPANESE -> "どこからでも：このコンピューター上でのみ待ち受け、Iroh がデバイスから送られたものを中継し、Tor を予備として使います。アドレスは、これを保存したときにランプが作り、保ち続ける鍵です。";
                case CHINESE -> "随处可达：它只在这台计算机上监听，由 Iroh 转交你的设备发来的内容，并以 Tor 作为后备。它的地址是一把密钥，由灯在你保存此设置时生成并一直保留。";
            };
        }

        /// What a new token says first while it serves from anywhere and the lamp has no address yet, as before it is saved.
        public String SAVE_AND_THE_LINK_AND_ITS_CODE_APPEAR_HERE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Save, and the link and its QR code appear here, with the lamp's address and this token. It is shown until you leave this page, or copy it now.";
                    case GERMAN -> "Speicher, und der Link und sein QR-Code erscheinen hier, mit der Adresse der Lampe und diesem Token. Er wird gezeigt, bis du diese Seite verlässt, oder kopier ihn jetzt.";
                    case SPANISH -> "Guarda, y el enlace y su código QR aparecen aquí, con la dirección de la lámpara y este token. Se muestra hasta que salgas de esta página, o cópialo ahora.";
                    case JAPANESE -> "保存すると、ランプのアドレスとこのトークンを含むリンクと QR コードがここに表示されます。このページを離れるまで表示されます。今コピーしても構いません。";
                    case CHINESE -> "保存后，包含灯的地址和这个令牌的链接及其二维码会出现在这里。在你离开此页面之前会一直显示，也可以现在复制。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Save, and the link and its QR code appear here, with the lamp's address and this token. It is shown until you leave this page, or copy it now.";
                case GERMAN -> "Speicher, und der Link und sein QR-Code erscheinen hier, mit der Adresse der Lampe und diesem Token. Er wird gezeigt, bis du diese Seite verlässt, oder kopier ihn jetzt.";
                case SPANISH -> "Guarda, y el enlace y su código QR aparecen aquí, con la dirección de la lámpara y este token. Se muestra hasta que salgas de esta página, o cópialo ahora.";
                case JAPANESE -> "保存すると、ランプのアドレスとこのトークンを含むリンクと QR コードがここに表示されます。このページを離れるまで表示されます。今コピーしても構いません。";
                case CHINESE -> "保存后，包含灯的地址和这个令牌的链接及其二维码会出现在这里。在你离开此页面之前会一直显示，也可以现在复制。";
            };
        }

        public String ADDRESS_FROM_ANYWHERE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Address from anywhere";
                case GERMAN -> "Adresse von überall";
                case SPANISH -> "Dirección desde cualquier lugar";
                case JAPANESE -> "どこからでも使えるアドレス";
                case CHINESE -> "随处可达的地址";
            };
        }

        /// What Copy beside the lamp's address from anywhere says to a pointer that rests on it.
        public String COPY_THE_ADDRESS_FROM_ANYWHERE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Copy the lamp's address for your own devices. The chat app then signs in with a token or a username and password.";
                    case GERMAN -> "Die Adresse der Lampe für deine eigenen Geräte kopieren. Die Chat-App meldet sich dann mit einem Token oder mit Benutzername und Passwort an.";
                    case SPANISH -> "Copiar la dirección de la lámpara para tus propios dispositivos. La app de chat inicia sesión luego con un token o con usuario y contraseña.";
                    case JAPANESE -> "自分のデバイス用にランプのアドレスをコピーします。チャットアプリはその後、トークンかユーザー名とパスワードでサインインします。";
                    case CHINESE -> "复制灯的地址，供你自己的设备使用。聊天应用随后用令牌或用户名和密码登录。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Copy the lamp's address for your own devices. The chat app then signs in with a token or a username and password.";
                case GERMAN -> "Die Adresse der Lampe für deine eigenen Geräte kopieren. Die Chat-App meldet sich dann mit einem Token oder mit Benutzername und Passwort an.";
                case SPANISH -> "Copiar la dirección de la lámpara para tus propios dispositivos. La app de chat inicia sesión luego con un token o con usuario y contraseña.";
                case JAPANESE -> "自分のデバイス用にランプのアドレスをコピーします。チャットアプリはその後、トークンかユーザー名とパスワードでサインインします。";
                case CHINESE -> "复制灯的地址，供你自己的设备使用。聊天应用随后用令牌或用户名和密码登录。";
            };
        }

        /// The button beside the lamp's address from anywhere that shows its QR code, the address alone.
        public String SHOW_THE_ADDRESS_CODE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "QR code";
                case GERMAN -> "QR-Code";
                case SPANISH -> "Código QR";
                case JAPANESE -> "QR コード";
                case CHINESE -> "二维码";
            };
        }

        public String HIDE_THE_ADDRESS_CODE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Hide the QR code";
                case GERMAN -> "QR-Code verbergen";
                case SPANISH -> "Ocultar el código QR";
                case JAPANESE -> "QR コードを隠す";
                case CHINESE -> "隐藏二维码";
            };
        }

        /// What stands beside the QR code of the lamp's address alone.
        public String THIS_CODE_HOLDS_THE_ADDRESS_ALONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "This code holds the address alone, and no secret. After scanning it, sign in in the chat app with a token or a username and password from below.";
                case GERMAN -> "Dieser Code enthält nur die Adresse, kein Geheimnis. Nach dem Scannen meldest du dich in der Chat-App mit einem Token oder mit Benutzername und Passwort von unten an.";
                case SPANISH -> "Este código contiene solo la dirección, ningún secreto. Después de escanearlo, inicia sesión en la app de chat con un token o con usuario y contraseña de abajo.";
                case JAPANESE -> "このコードにはアドレスだけが入っており、秘密は含まれません。読み取った後、チャットアプリで下のトークンかユーザー名とパスワードでサインインしてください。";
                case CHINESE -> "此码只包含地址，不含任何机密。扫描后，在聊天应用中用下方的令牌或用户名和密码登录。";
            };
        }

        public String NO_OTHER_CHAT_APP_CAN_REACH_IT(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "No other chat app can reach " + genie + ".";
                case GERMAN -> "Keine andere Chat-App erreicht " + genie + ".";
                case SPANISH -> "Ninguna otra app de chat puede llegar a " + genie + ".";
                case JAPANESE -> "他のチャットアプリは " + genie + " に接続できません。";
                case CHINESE -> "其他聊天应用都无法访问 " + genie + "。";
            };
        }

        public String CHAT_APPS_ON_THIS_COMPUTER_REACH_IT(String genie, String port) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Chat apps on this computer reach " + genie + " at http://localhost:" + port + ", with a token.";
                case GERMAN -> "Chat-Apps auf diesem Rechner erreichen " + genie + " unter http://localhost:" + port + ", mit einem Token.";
                case SPANISH -> "Las apps de chat de este equipo llegan a " + genie + " en http://localhost:" + port + ", con un token.";
                case JAPANESE -> "このコンピューターのチャットアプリが、トークンを使って http://localhost:" + port + " で " + genie + " に接続できます。";
                case CHINESE -> "这台电脑上的聊天应用可以凭令牌通过 http://localhost:" + port + " 访问 " + genie + "。";
            };
        }

        public String OTHER_MACHINES_REACH_IT_TOO_PUT_HTTPS_IN_FRONT(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Other machines reach " + genie + " too, with a token. oillamp speaks plain HTTP, which anyone on the way can read: put HTTPS in front of it, with a reverse proxy or a tunnel.";
                case GERMAN -> "Auch andere Rechner erreichen " + genie + ", mit einem Token. oillamp spricht einfaches HTTP, das jeder auf dem Weg mitlesen kann: Setz HTTPS davor, mit einem Reverse-Proxy oder einem Tunnel.";
                case SPANISH -> "Otros equipos también llegan a " + genie + ", con un token. oillamp habla HTTP simple, que cualquiera en el camino puede leer: pon HTTPS delante, con un proxy inverso o un túnel.";
                case JAPANESE -> "他のマシンもトークンを使って " + genie + " に接続できます。oillamp が話すのは素の HTTP で、途中で誰でも読めます。リバースプロキシやトンネルで、前に HTTPS を置いてください。";
                case CHINESE -> "其他机器也可以凭令牌访问 " + genie + "。oillamp 使用的是普通 HTTP，途经的任何人都能读取：请用反向代理或隧道在它前面加上 HTTPS。";
            };
        }

        public String PORT_ON_THIS_COMPUTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "PORT";
                case GERMAN -> "PORT";
                case SPANISH -> "PUERTO";
                case JAPANESE -> "ポート";
                case CHINESE -> "端口";
            };
        }

        public String THE_PORT_IT_LISTENS_ON_FROM_1024_TO_65535() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The port on this computer it listens on, from 1024 to 65535.";
                case GERMAN -> "Der Port auf diesem Rechner, auf dem er lauscht, von 1024 bis 65535.";
                case SPANISH -> "El puerto de este equipo en el que escucha, del 1024 al 65535.";
                case JAPANESE -> "このコンピューターで待ち受けるポート。1024〜65535。";
                case CHINESE -> "它在这台电脑上监听的端口，1024 到 65535。";
            };
        }

        /// The heading of the tokens and the logins: how a chat app signs in, apart from where it finds the genie.
        public String TOKENS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "SIGNING IN";
                case GERMAN -> "ANMELDUNG";
                case SPANISH -> "INICIO DE SESIÓN";
                case JAPANESE -> "サインイン";
                case CHINESE -> "登录";
            };
        }

        public String GENIES_KEEPS_ONLY_A_HASH_OF_EACH_TOKEN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Each chat app signs in with a token. Oillamp - GUI keeps only a hash of each, so it cannot show one again.";
                    case GERMAN -> "Jede Chat-App meldet sich mit einem Token an. Oillamp - GUI behält von jedem nur einen Hash und kann es daher nicht noch einmal zeigen.";
                    case SPANISH -> "Cada app de chat entra con un token. Oillamp - GUI guarda solo un hash de cada uno, así que no puede volver a mostrarlo.";
                    case JAPANESE -> "チャットアプリはトークンで接続します。Oillamp - GUI は各トークンのハッシュしか残さないため、もう一度表示することはできません。";
                    case CHINESE -> "每个聊天应用都用令牌登录。Oillamp - GUI 只保留每个令牌的哈希，因此无法再次显示它。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Each chat app signs in with a token. Genies keeps only a hash of each, so it cannot show one again.";
                case GERMAN -> "Jede Chat-App meldet sich mit einem Token an. Genies behält von jedem nur einen Hash und kann es daher nicht noch einmal zeigen.";
                case SPANISH -> "Cada app de chat entra con un token. Genies guarda solo un hash de cada uno, así que no puede volver a mostrarlo.";
                case JAPANESE -> "チャットアプリはトークンで接続します。Genies は各トークンのハッシュしか残さないため、もう一度表示することはできません。";
                case CHINESE -> "每个聊天应用都用令牌登录。Genies 只保留每个令牌的哈希，因此无法再次显示它。";
            };
        }

        public String NO_TOKENS_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "No tokens yet.";
                case GERMAN -> "Noch keine Tokens.";
                case SPANISH -> "Aún no hay tokens.";
                case JAPANESE -> "トークンはまだありません。";
                case CHINESE -> "还没有令牌。";
            };
        }

        public String NEW_TOKEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New token";
                case GERMAN -> "Neues Token";
                case SPANISH -> "Nuevo token";
                case JAPANESE -> "新しいトークン";
                case CHINESE -> "新令牌";
            };
        }

        public String FROM_USERNAME_AND_PASSWORD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Username and password";
                case GERMAN -> "Benutzername und Passwort";
                case SPANISH -> "Usuario y contraseña";
                case JAPANESE -> "ユーザー名とパスワード";
                case CHINESE -> "用户名和密码";
            };
        }

        public String USERNAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Username";
                case GERMAN -> "Benutzername";
                case SPANISH -> "Usuario";
                case JAPANESE -> "ユーザー名";
                case CHINESE -> "用户名";
            };
        }

        public String PASSWORD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Password";
                case GERMAN -> "Passwort";
                case SPANISH -> "Contraseña";
                case JAPANESE -> "パスワード";
                case CHINESE -> "密码";
            };
        }

        public String REPEAT_PASSWORD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Repeat password";
                case GERMAN -> "Passwort wiederholen";
                case SPANISH -> "Repite la contraseña";
                case JAPANESE -> "パスワードを再入力";
                case CHINESE -> "再次输入密码";
            };
        }

        public String WHAT_A_LOGIN_IS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What a login is";
                case GERMAN -> "Was eine Anmeldung ist";
                case SPANISH -> "Qué es un acceso";
                case JAPANESE -> "ログインとは";
                case CHINESE -> "什么是登录";
            };
        }

        public String A_TOKEN_IS_HARD_TO_TYPE_A_LOGIN_IS_NOT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A token is easy to scan or paste, and hard to type. A login is easy to type: the chat app asks for the username and the password.";
                case GERMAN -> "Ein Token lässt sich leicht scannen oder einfügen, aber schwer tippen. Eine Anmeldung lässt sich leicht tippen: Die Chat-App fragt nach Benutzername und Passwort.";
                case SPANISH -> "Un token es fácil de escanear o pegar, y difícil de escribir. Un acceso es fácil de escribir: la app de chat pide el usuario y la contraseña.";
                case JAPANESE -> "トークンはスキャンや貼り付けは簡単ですが、入力するのは大変です。ログインなら入力は簡単です。チャットアプリがユーザー名とパスワードを尋ねます。";
                case CHINESE -> "令牌便于扫描或粘贴，却难以手动输入。登录则很好输入：聊天应用会询问用户名和密码。";
            };
        }

        public String THE_APP_MAKES_THE_TOKEN_FROM_YOUR_USERNAME_AND_PASSWORD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The app makes the token from your username and password. Only a hash of it is kept; the password itself is never saved.";
                case GERMAN -> "Die App erstellt das Token aus deinem Benutzernamen und Passwort. Nur ein Hash davon wird behalten; das Passwort selbst wird nie gespeichert.";
                case SPANISH -> "La app crea el token a partir de tu usuario y contraseña. Solo se guarda un hash de él; la contraseña en sí nunca se guarda.";
                case JAPANESE -> "アプリはユーザー名とパスワードからトークンを作ります。残るのはそのハッシュだけで、パスワード自体は保存されません。";
                case CHINESE -> "应用会根据你的用户名和密码生成令牌。只保留它的哈希；密码本身从不保存。";
            };
        }

        public String AFTER_10_WRONG_TOKENS_FROM_ONE_ADDRESS(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "After 10 wrong tokens from one address within a minute, " + genie + " refuses that address until the minute is over. Still, choose a password that is hard to guess.";
                case GERMAN -> "Nach 10 falschen Tokens von einer Adresse innerhalb einer Minute weist " + genie + " diese Adresse ab, bis die Minute um ist. Wähl trotzdem ein Passwort, das schwer zu erraten ist.";
                case SPANISH -> "Tras 10 tokens erróneos desde una dirección en un minuto, " + genie + " rechaza esa dirección hasta que pase el minuto. Aun así, elige una contraseña difícil de adivinar.";
                case JAPANESE -> "1 分以内に同じアドレスから間違ったトークンが 10 回届くと、" + genie + " はその 1 分が過ぎるまでそのアドレスを拒否します。それでも、推測されにくいパスワードを選んでください。";
                case CHINESE -> "同一地址在一分钟内发送 10 个错误令牌后，" + genie + " 会拒绝该地址，直到这一分钟结束。不过，仍请选择难以猜到的密码。";
            };
        }

        public String A_USERNAME_HAS_1_TO_64_CHARACTERS_WITHOUT_A_BAR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A username has 1 to 64 characters, without |";
                case GERMAN -> "Ein Benutzername hat 1 bis 64 Zeichen, ohne |";
                case SPANISH -> "Un usuario tiene de 1 a 64 caracteres, sin |";
                case JAPANESE -> "ユーザー名は 1〜64 文字で、| は使えません";
                case CHINESE -> "用户名为 1 到 64 个字符，不含 |";
            };
        }

        public String THIS_USERNAME_IS_TAKEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "This username is taken";
                case GERMAN -> "Dieser Benutzername ist vergeben";
                case SPANISH -> "Este usuario ya existe";
                case JAPANESE -> "このユーザー名は使用済みです";
                case CHINESE -> "该用户名已被占用";
            };
        }

        public String A_PASSWORD_HAS_AT_LEAST_12_CHARACTERS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A password has at least 12 characters";
                case GERMAN -> "Ein Passwort hat mindestens 12 Zeichen";
                case SPANISH -> "Una contraseña tiene al menos 12 caracteres";
                case JAPANESE -> "パスワードは 12 文字以上です";
                case CHINESE -> "密码至少 12 个字符";
            };
        }

        public String TYPE_THE_PASSWORD_TWICE_THE_SAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Type the password twice the same";
                case GERMAN -> "Gib das Passwort zweimal gleich ein";
                case SPANISH -> "Escribe la misma contraseña dos veces";
                case JAPANESE -> "同じパスワードを 2 回入力してください";
                case CHINESE -> "请两次输入相同的密码";
            };
        }

        public String MAKING_THE_LOGIN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Making the login…";
                case GERMAN -> "Anmeldung wird erstellt…";
                case SPANISH -> "Creando el acceso…";
                case JAPANESE -> "ログインを作成中…";
                case CHINESE -> "正在生成登录…";
            };
        }

        public String REMOVE_THE_LOGIN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove the login: a chat app that signs in with it no longer can";
                case GERMAN -> "Anmeldung entfernen: Eine Chat-App, die sich damit anmeldet, kann es nicht mehr";
                case SPANISH -> "Quitar el acceso: una app de chat que entre con él ya no podrá";
                case JAPANESE -> "ログインを削除：これで接続していたチャットアプリは接続できなくなります";
                case CHINESE -> "删除登录：用它登录的聊天应用将无法再登录";
            };
        }

        public String REMOVE_THE_TOKEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove the token: a chat app that signs in with it no longer can";
                case GERMAN -> "Token entfernen: Eine Chat-App, die sich damit anmeldet, kann es nicht mehr";
                case SPANISH -> "Quitar el token: una app de chat que entre con él ya no podrá";
                case JAPANESE -> "トークンを削除：これで接続していたチャットアプリは接続できなくなります";
                case CHINESE -> "删除令牌：用它登录的聊天应用将无法再登录";
            };
        }

        /// A token's tag while its hash is not saved yet.
        public String NOT_SAVED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "not saved yet";
                case GERMAN -> "noch nicht gespeichert";
                case SPANISH -> "aún sin guardar";
                case JAPANESE -> "未保存";
                case CHINESE -> "尚未保存";
            };
        }

        public String COPY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Copy";
                case GERMAN -> "Kopieren";
                case SPANISH -> "Copiar";
                case JAPANESE -> "コピー";
                case CHINESE -> "复制";
            };
        }

        public String COPIED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Copied";
                case GERMAN -> "Kopiert";
                case SPANISH -> "Copiado";
                case JAPANESE -> "コピーしました";
                case CHINESE -> "已复制";
            };
        }

        public String A_CHAT_APP_THAT_SCANS_THIS_GETS_THE_ADDRESS_AND_THE_TOKEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Setup code with the address and the token: whoever scans it is signed in at once. Show it to your own devices only.";
                case GERMAN -> "Einrichtungscode mit Adresse und Token: Wer ihn scannt, ist sofort angemeldet. Zeig ihn nur deinen eigenen Geräten.";
                case SPANISH -> "Código de configuración con la dirección y el token: quien lo escanee inicia sesión al instante. Muéstralo solo a tus propios dispositivos.";
                case JAPANESE -> "アドレスとトークンが入った設定用コードです。読み取った人はすぐにサインインできます。自分のデバイスにだけ見せてください。";
                case CHINESE -> "包含地址和令牌的设置码：扫描者会立即登录。只给你自己的设备看。";
            };
        }

        /// What follows [#A_CHAT_APP_THAT_SCANS_THIS_GETS_THE_ADDRESS_AND_THE_TOKEN] for an address the user may correct; not for the lamp's own address from anywhere.
        public String CORRECT_THE_ADDRESS_IF_THE_APP_HAS_TO_USE_ANOTHER_ONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Correct the address if the app has to use another one.";
                case GERMAN -> "Korrigiere die Adresse, wenn die App eine andere braucht.";
                case SPANISH -> "Corrige la dirección si la app necesita otra.";
                case JAPANESE -> "アプリが別のアドレスを使う場合は直してください。";
                case CHINESE -> "如果应用需要使用其他地址，请更正。";
            };
        }

        public String THIS_ADDRESS_WORKS_ON_THIS_COMPUTER_ONLY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "This address works on this computer only. For a phone, choose that it is open to other machines.";
                case GERMAN -> "Diese Adresse funktioniert nur auf diesem Computer. Für ein Handy muss er für andere Geräte offen sein.";
                case SPANISH -> "Esta dirección solo funciona en este ordenador. Para un móvil, elige que esté abierto a otras máquinas.";
                case JAPANESE -> "このアドレスはこのコンピューターでのみ使えます。スマートフォンで使うには、他のマシンにも公開してください。";
                case CHINESE -> "此地址仅在这台计算机上有效。若要在手机上使用，请选择对其他机器开放。";
            };
        }

        public String WEB_PAGES_THAT_MAY_USE_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WEB PAGES THAT MAY USE IT";
                case GERMAN -> "WEBSEITEN, DIE IHN NUTZEN DÜRFEN";
                case SPANISH -> "PÁGINAS WEB QUE PUEDEN USARLO";
                case JAPANESE -> "使用できる Web ページ";
                case CHINESE -> "可以使用它的网页";
            };
        }

        public String ONE_PER_LINE_SUCH_AS_HTTPS_CHAT_EXAMPLE_COM() {
            return switch (lang.spoken()) {
                case ENGLISH -> "One per line, such as https://chat.example.com. Apps and scripts need none.";
                case GERMAN -> "Eine pro Zeile, etwa https://chat.example.com. Apps und Skripte brauchen keine.";
                case SPANISH -> "Una por línea, como https://chat.example.com. Las apps y los scripts no necesitan ninguna.";
                case JAPANESE -> "1 行に 1 つ。例：https://chat.example.com。アプリやスクリプトには不要です。";
                case CHINESE -> "每行一个，如 https://chat.example.com。应用和脚本不需要。";
            };
        }

        public String NAMES_IT_ANSWERS_TO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "NAMES IT ANSWERS TO";
                case GERMAN -> "NAMEN, AUF DIE ER HÖRT";
                case SPANISH -> "NOMBRES A LOS QUE RESPONDE";
                case JAPANESE -> "応答する名前";
                case CHINESE -> "它响应的名字";
            };
        }

        public String BESIDES_LOCALHOST_ONE_PER_LINE_SUCH_AS_AGENT_EXAMPLE_COM() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Besides localhost, one per line, such as agent.example.com: the names other machines reach it by.";
                case GERMAN -> "Außer localhost, einer pro Zeile, etwa agent.example.com: die Namen, unter denen andere Rechner ihn erreichen.";
                case SPANISH -> "Además de localhost, uno por línea, como agent.example.com: los nombres con los que lo alcanzan otros equipos.";
                case JAPANESE -> "localhost 以外に、1 行に 1 つ。例：agent.example.com。他のマシンが接続に使う名前です。";
                case CHINESE -> "除 localhost 外，每行一个，如 agent.example.com：其他机器访问它所用的名字。";
            };
        }

        // ─── saving ────────────────────────────────────────────────────────────────────────

        public String UNDO_CHANGES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Undo changes";
                case GERMAN -> "Änderungen verwerfen";
                case SPANISH -> "Deshacer los cambios";
                case JAPANESE -> "変更を元に戻す";
                case CHINESE -> "撤销更改";
            };
        }

        public String SAVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save";
                case GERMAN -> "Speichern";
                case SPANISH -> "Guardar";
                case JAPANESE -> "保存";
                case CHINESE -> "保存";
            };
        }

        public String SAVING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saving…";
                case GERMAN -> "Speichere…";
                case SPANISH -> "Guardando…";
                case JAPANESE -> "保存中…";
                case CHINESE -> "正在保存…";
            };
        }

        public String WRITE_THESE_SETTINGS_INTO_THE_GENIES_LAMP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Write these settings into the sandbox's lamp";
                    case GERMAN -> "Diese Einstellungen in die Lampe der Sandbox schreiben";
                    case SPANISH -> "Escribir estos ajustes en la lámpara del sandbox";
                    case JAPANESE -> "この設定をサンドボックスのランプに書き込みます";
                    case CHINESE -> "将这些设置写入沙箱的灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Write these settings into the genie's lamp";
                case GERMAN -> "Diese Einstellungen in die Lampe des Dschinns schreiben";
                case SPANISH -> "Escribir estos ajustes en la lámpara del genio";
                case JAPANESE -> "この設定をジーニーのランプに書き込みます";
                case CHINESE -> "将这些设置写入精灵的神灯";
            };
        }

        // ─── how it works ──────────────────────────────────────────────────────────────────

        public String HOW_HOST_ACCESS_WORKS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "How host access works";
                case GERMAN -> "So funktioniert der Rechnerzugriff";
                case SPANISH -> "Cómo funciona el acceso al equipo";
                case JAPANESE -> "ホストへのアクセスのしくみ";
                case CHINESE -> "主机访问是如何运作的";
            };
        }

        public String FOLD_THE_EXPLANATION_AWAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Fold the explanation away";
                case GERMAN -> "Erklärung einklappen";
                case SPANISH -> "Ocultar la explicación";
                case JAPANESE -> "説明を閉じる";
                case CHINESE -> "收起说明";
            };
        }

        public String HOW_IT_WORKS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "HOW IT WORKS";
                case GERMAN -> "SO FUNKTIONIERT ES";
                case SPANISH -> "CÓMO FUNCIONA";
                case JAPANESE -> "しくみ";
                case CHINESE -> "运作方式";
            };
        }

        public String A_REQUEST_THE_ALLOWLISTS_THE_CHECKER_YOU_WHERE_ASKED_IT_HAPPENS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A request  →  the allowlists  →  the checker  →  you, where asked  →  it happens";
                case GERMAN -> "Eine Anfrage  →  die Ordnerlisten  →  der Prüfer  →  du, wo du gefragt wirst  →  sie wird ausgeführt";
                case SPANISH -> "Una petición  →  las listas de carpetas  →  el revisor  →  tú, donde se te pregunta  →  se lleva a cabo";
                case JAPANESE -> "リクエスト  →  許可リスト  →  チェッカー  →  確認がある場合はあなた  →  実行";
                case CHINESE -> "请求  →  允许列表  →  审核模型  →  需要询问时由你决定  →  执行";
            };
        }

        public String THE_ALLOWLISTS_ARE_CHECKED_BY_OILLAMP_ITSELF() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The allowlists are checked by oillamp itself, not by a model. A path outside them is refused at once, unless you are asked. Each folder includes everything below it, and a link cannot lead out of one. A folder it may change, it may read too.";
                case GERMAN -> "Die Ordnerlisten prüft oillamp selbst, kein Modell. Ein Pfad außerhalb wird sofort abgelehnt, außer du wirst gefragt. Jeder Ordner schließt alles darunter ein, und ein Link führt nicht aus ihm hinaus. Einen Ordner, den er ändern darf, darf er auch lesen.";
                case SPANISH -> "Las listas de carpetas las comprueba el propio oillamp, no un modelo. Una ruta fuera de ellas se rechaza enseguida, salvo que se te pregunte. Cada carpeta incluye todo lo que hay debajo, y un enlace no puede sacar de ella. Una carpeta que puede cambiar, también puede leerla.";
                case JAPANESE -> "許可リストは、モデルではなく oillamp 自身が確認します。リストの外のパスは、あなたに確認する場合を除き、すぐに拒否されます。各フォルダーはその下のすべてを含み、リンクでフォルダーの外へ出ることはできません。変更してよいフォルダーは、読み取りもできます。";
                case CHINESE -> "允许列表由 oillamp 自己检查，而不是由模型检查。列表以外的路径会被立即拒绝，除非会询问你。每个文件夹都包括它下面的所有内容，链接也无法通向文件夹之外。可以修改的文件夹，也可以读取。";
            };
        }

        public String THE_CHECKER_IS_ANOTHER_AI_MODEL_IT_SEES_YOUR_INSTRUCTIONS_AND_WHAT_THE_GENIE_DOES(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The checker is another AI model. oillamp asks it about every request, with your instructions, what you asked " + genie + " and what it just did, and the checker allows or refuses. What " + genie + " writes is only information to it: nothing " + genie + " writes can change your instructions.";
                case GERMAN -> "Der Prüfer ist ein anderes KI-Modell. oillamp fragt ihn bei jeder Anfrage, mit deinen Anweisungen, deinem Auftrag an " + genie + " und dem, was er gerade getan hat, und der Prüfer erlaubt oder verweigert. Was " + genie + " schreibt, ist für ihn nur Information: Nichts davon kann deine Anweisungen ändern.";
                case SPANISH -> "El revisor es otro modelo de IA. oillamp le pregunta por cada petición, con tus instrucciones, lo que le pediste a " + genie + " y lo que acaba de hacer, y el revisor la permite o la rechaza. Lo que escribe " + genie + " es solo información para él: nada de lo que escriba puede cambiar tus instrucciones.";
                case JAPANESE -> "チェッカーは別の AI モデルです。oillamp はリクエストのたびに、あなたの指示、あなたが " + genie + " に頼んだこと、" + genie + " が直前にしたことを添えてチェッカーに尋ね、チェッカーが許可か拒否を決めます。" + genie + " が書いたことはあくまで情報で、あなたの指示を変えることはできません。";
                case CHINESE -> "审核模型是另一个 AI 模型。每个请求，oillamp 都会带上你的指示、你交给 " + genie + " 的任务和它刚做过的事去问它，由它决定允许还是拒绝。" + genie + " 写的内容对它来说只是参考信息，改变不了你的指示。";
            };
        }

        public String WHEN_YOU_ARE_ASKED_THE_QUESTION_APPEARS_AT_THE_TOP_OF_THE_GENIES_PAGES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "When you are asked, the question appears at the top of the sandbox's pages, with Refuse and Allow. No answer within a minute counts as no.";
                    case GERMAN -> "Wirst du gefragt, erscheint die Frage oben auf den Seiten der Sandbox, mit Ablehnen und Erlauben. Kommt binnen einer Minute keine Antwort, gilt das als Nein.";
                    case SPANISH -> "Cuando se te pregunta, la pregunta aparece arriba, en las páginas del sandbox, con Rechazar y Permitir. Si no respondes en un minuto, cuenta como un no.";
                    case JAPANESE -> "確認が必要なときは、サンドボックスのページの上部に「拒否」と「許可」付きで質問が表示されます。1 分以内に答えがなければ「いいえ」として扱われます。";
                    case CHINESE -> "需要询问你时，问题会出现在沙箱页面的顶部，并附有“拒绝”和“允许”。一分钟内没有回答就算作拒绝。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "When you are asked, the question appears at the top of the genie's pages, with Refuse and Allow. No answer within a minute counts as no.";
                case GERMAN -> "Wirst du gefragt, erscheint die Frage oben auf den Seiten des Dschinns, mit Ablehnen und Erlauben. Kommt binnen einer Minute keine Antwort, gilt das als Nein.";
                case SPANISH -> "Cuando se te pregunta, la pregunta aparece arriba, en las páginas del genio, con Rechazar y Permitir. Si no respondes en un minuto, cuenta como un no.";
                case JAPANESE -> "確認が必要なときは、ジーニーのページの上部に「拒否」と「許可」付きで質問が表示されます。1 分以内に答えがなければ「いいえ」として扱われます。";
                case CHINESE -> "需要询问你时，问题会出现在精灵页面的顶部，并附有“拒绝”和“允许”。一分钟内没有回答就算作拒绝。";
            };
        }

        public String A_COMMAND_ONCE_ALLOWED_IS_NOT_FENCED_BY_THE_ALLOWLISTS_BEYOND_WHERE_IT_STARTS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "One limit to know: a command, once allowed, is not fenced by the allowlists beyond the folder it starts in. It can do anything you can, so only the checker and you stand between a command and your files.";
                case GERMAN -> "Eine Grenze solltest du kennen: Ein erlaubter Befehl wird von den Ordnerlisten nur darin begrenzt, wo er startet. Er kann alles, was du kannst, also stehen nur der Prüfer und du zwischen einem Befehl und deinen Dateien.";
                case SPANISH -> "Un límite que conviene saber: un comando, una vez permitido, no queda cercado por las listas más allá de la carpeta en la que empieza. Puede hacer todo lo que tú puedes, así que entre un comando y tus archivos solo estáis el revisor y tú.";
                case JAPANESE -> "知っておくべき限界がひとつあります。許可されたコマンドは、開始するフォルダー以外は許可リストで制限されません。コマンドはあなたができることを何でもできるので、コマンドとあなたのファイルの間に立つのはチェッカーとあなただけです。";
                case CHINESE -> "有一个限制需要知道：命令一旦被允许，允许列表只限制它从哪个文件夹开始，此外不再约束它。它能做你能做的任何事，所以挡在命令和你的文件之间的，只有审核模型和你。";
            };
        }

        /// The heading of the banner that says the page has changes not saved yet.
        public String NOT_SAVED_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Not saved yet";
                case GERMAN -> "Noch nicht gespeichert";
                case SPANISH -> "Aún sin guardar";
                case JAPANESE -> "まだ保存されていません";
                case CHINESE -> "尚未保存";
            };
        }

        /// While the genie sleeps: which `parts` have changes, such as "Web and AG-UI", and that only Save
        /// puts them into effect.
        public String YOUR_CHANGES_TO_LIVE_ON_THIS_PAGE_ONLY(String parts, String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Your changes to " + parts + " are only on this page. " + genie + " starts with what is saved.";
                    case GERMAN -> "Deine Änderungen an " + parts + " gibt es nur auf dieser Seite. " + genie + " startet mit dem, was gespeichert ist.";
                    case SPANISH -> "Tus cambios en " + parts + " solo están en esta página. " + genie + " se inicia con lo que está guardado.";
                    case JAPANESE -> parts + " への変更はこのページにしかありません。" + genie + " は保存された設定で起動します。";
                    case CHINESE -> "你对" + parts + "的更改只在这个页面上。" + genie + " 启动时使用的是已保存的设置。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Your changes to " + parts + " are only on this page. " + genie + " wakes with what is saved.";
                case GERMAN -> "Deine Änderungen an " + parts + " gibt es nur auf dieser Seite. " + genie + " wacht mit dem auf, was gespeichert ist.";
                case SPANISH -> "Tus cambios en " + parts + " solo están en esta página. " + genie + " despierta con lo que está guardado.";
                case JAPANESE -> parts + " への変更はこのページにしかありません。" + genie + " は保存された設定で目覚めます。";
                case CHINESE -> "你对" + parts + "的更改只在这个页面上。" + genie + " 醒来时使用的是已保存的设置。";
            };
        }

        /// The user asked the genie to wake while `parts` had changes not saved yet: it waits.
        public String IT_WAITS_TO_WAKE_UNTIL_YOU_SAVE_OR_DISCARD(String parts, String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " has not started yet: your changes to " + parts + " are not saved. Save them, and it starts with them; discard them, and it starts with what is saved.";
                    case GERMAN -> genie + " ist noch nicht gestartet: Deine Änderungen an " + parts + " sind nicht gespeichert. Speichere sie, dann startet " + genie + " mit ihnen; verwirf sie, dann mit dem, was gespeichert ist.";
                    case SPANISH -> genie + " aún no se ha iniciado: tus cambios en " + parts + " no están guardados. Guárdalos y se iniciará con ellos; descártalos y se iniciará con lo guardado.";
                    case JAPANESE -> genie + " はまだ起動していません。" + parts + " への変更が保存されていません。保存すると変更を反映して起動し、破棄すると保存済みの設定で起動します。";
                    case CHINESE -> genie + " 还没有启动：你对" + parts + "的更改尚未保存。保存后，它会带着这些更改启动；放弃后，它会使用已保存的设置启动。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " has not woken yet: your changes to " + parts + " are not saved. Save them, and it wakes with them; discard them, and it wakes with what is saved.";
                case GERMAN -> genie + " ist noch nicht aufgewacht: Deine Änderungen an " + parts + " sind nicht gespeichert. Speichere sie, dann wacht " + genie + " mit ihnen auf; verwirf sie, dann mit dem, was gespeichert ist.";
                case SPANISH -> genie + " aún no ha despertado: tus cambios en " + parts + " no están guardados. Guárdalos y despertará con ellos; descártalos y despertará con lo guardado.";
                case JAPANESE -> genie + " はまだ目覚めていません。" + parts + " への変更が保存されていません。保存すると変更を反映して目覚め、破棄すると保存済みの設定で目覚めます。";
                case CHINESE -> genie + " 还没有醒来：你对" + parts + "的更改尚未保存。保存后，它会带着这些更改醒来；放弃后，它会使用已保存的设置醒来。";
            };
        }

        /// The genie is awake, and `parts` have changes not saved: they do nothing.
        public String IT_WOKE_WITHOUT_YOUR_CHANGES_TO(String parts, String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " started with what is saved: your changes to " + parts + " are not saved and do nothing. Stop it to save them, or undo them.";
                    case GERMAN -> genie + " ist mit dem gestartet, was gespeichert ist: Deine Änderungen an " + parts + " sind nicht gespeichert und wirken nicht. Stoppe " + genie + ", um sie zu speichern, oder mach sie rückgängig.";
                    case SPANISH -> genie + " se inició con lo guardado: tus cambios en " + parts + " no están guardados y no tienen efecto. Detenlo para guardarlos, o deshazlos.";
                    case JAPANESE -> genie + " は保存された設定で起動しました。" + parts + " への変更は保存されておらず、効果がありません。保存するには停止するか、変更を元に戻してください。";
                    case CHINESE -> genie + " 已使用已保存的设置启动：你对" + parts + "的更改尚未保存，不会生效。停止它后再保存，或者撤销这些更改。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " woke with what is saved: your changes to " + parts + " are not saved and do nothing. Send it to sleep to save them, or undo them.";
                case GERMAN -> genie + " ist mit dem aufgewacht, was gespeichert ist: Deine Änderungen an " + parts + " sind nicht gespeichert und wirken nicht. Schick " + genie + " schlafen, um sie zu speichern, oder mach sie rückgängig.";
                case SPANISH -> genie + " despertó con lo guardado: tus cambios en " + parts + " no están guardados y no tienen efecto. Mándalo a dormir para guardarlos, o deshazlos.";
                case JAPANESE -> genie + " は保存された設定で目覚めました。" + parts + " への変更は保存されておらず、効果がありません。保存するには眠らせるか、変更を元に戻してください。";
                case CHINESE -> genie + " 已使用已保存的设置醒来：你对" + parts + "的更改尚未保存，不会生效。让它入睡后再保存，或者撤销这些更改。";
            };
        }

        public String SAVE_AND_WAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Save and start";
                    case GERMAN -> "Speichern und starten";
                    case SPANISH -> "Guardar e iniciar";
                    case JAPANESE -> "保存して起動";
                    case CHINESE -> "保存并启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Save and wake";
                case GERMAN -> "Speichern und wecken";
                case SPANISH -> "Guardar y despertar";
                case JAPANESE -> "保存して起こす";
                case CHINESE -> "保存并唤醒";
            };
        }

        public String DISCARD_AND_WAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Discard and start";
                    case GERMAN -> "Verwerfen und starten";
                    case SPANISH -> "Descartar e iniciar";
                    case JAPANESE -> "破棄して起動";
                    case CHINESE -> "放弃并启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Discard and wake";
                case GERMAN -> "Verwerfen und wecken";
                case SPANISH -> "Descartar y despertar";
                case JAPANESE -> "破棄して起こす";
                case CHINESE -> "放弃并唤醒";
            };
        }

        /// What the banner's Save says to a pointer that rests on it.
        public String SAVE_EVERY_PART_WITH_CHANGES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Write the changes of every part into the sandbox's lamp";
                    case GERMAN -> "Die Änderungen aller Bereiche in die Lampe der Sandbox schreiben";
                    case SPANISH -> "Escribir los cambios de todas las partes en la lámpara del sandbox";
                    case JAPANESE -> "すべての項目の変更をサンドボックスのランプに書き込みます";
                    case CHINESE -> "把所有部分的更改写入沙箱的灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Write the changes of every part into the genie's lamp";
                case GERMAN -> "Die Änderungen aller Bereiche in die Lampe des Dschinns schreiben";
                case SPANISH -> "Escribir los cambios de todas las partes en la lámpara del genio";
                case JAPANESE -> "すべての項目の変更をジーニーのランプに書き込みます";
                case CHINESE -> "把所有部分的更改写入精灵的灯";
            };
        }

        /// `names` in a row, the last two joined with "and", such as "Web and AG-UI".
        public String AND(java.util.List<String> names) {
            return switch (lang.spoken()) {
                case ENGLISH -> joined(names, ", ", " and ");
                case GERMAN -> joined(names, ", ", " und ");
                case SPANISH -> joined(names, ", ", " y ");
                case JAPANESE -> String.join("、", names);
                case CHINESE -> String.join("、", names);
            };
        }

        /// Before the address the AG-UI server listens at, while it runs.
        public String LISTENING_AT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Listening at";
                case GERMAN -> "Erreichbar unter";
                case SPANISH -> "Escuchando en";
                case JAPANESE -> "待ち受け中：";
                case CHINESE -> "正在监听";
            };
        }

        /// What Copy beside the server's address says to a pointer that rests on it.
        public String COPY_THE_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Copy the address, for a chat app on this computer";
                case GERMAN -> "Die Adresse kopieren, für eine Chat-App auf diesem Computer";
                case SPANISH -> "Copiar la dirección, para una app de chat en este ordenador";
                case JAPANESE -> "このコンピューターのチャットアプリ用にアドレスをコピー";
                case CHINESE -> "复制地址，供这台计算机上的聊天应用使用";
            };
        }

        public String NOT_RUNNING_IT_STARTS_WHEN_WAKES(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Not running: " + genie + " is stopped. The server starts when " + genie + " starts.";
                    case GERMAN -> "Läuft nicht: " + genie + " ist gestoppt. Der Server startet, wenn " + genie + " startet.";
                    case SPANISH -> "No está en marcha: " + genie + " está detenido. El servidor arranca cuando " + genie + " se inicia.";
                    case JAPANESE -> "停止中：" + genie + " は停止しています。" + genie + " が起動するとサーバーが起動します。";
                    case CHINESE -> "未运行：" + genie + " 已停止。" + genie + " 启动时服务器才会启动。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Not running: " + genie + " sleeps. The server starts when " + genie + " wakes.";
                case GERMAN -> "Läuft nicht: " + genie + " schläft. Der Server startet, wenn " + genie + " aufwacht.";
                case SPANISH -> "No está en marcha: " + genie + " duerme. El servidor arranca cuando " + genie + " despierta.";
                case JAPANESE -> "停止中：" + genie + " は眠っています。" + genie + " が目覚めるとサーバーが起動します。";
                case CHINESE -> "未运行：" + genie + " 正在睡眠。" + genie + " 醒来时服务器才会启动。";
            };
        }

        public String NOT_RUNNING_AG_UI_IS_OFF() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Not running: AG-UI is off.";
                case GERMAN -> "Läuft nicht: AG-UI ist aus.";
                case SPANISH -> "No está en marcha: AG-UI está desactivado.";
                case JAPANESE -> "停止中：AG-UI はオフです。";
                case CHINESE -> "未运行：AG-UI 已关闭。";
            };
        }

        public String NOT_RUNNING_IT_WOKE_WITH_AG_UI_OFF(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Not running: " + genie + " started with AG-UI off.";
                    case GERMAN -> "Läuft nicht: " + genie + " ist mit ausgeschaltetem AG-UI gestartet.";
                    case SPANISH -> "No está en marcha: " + genie + " se inició con AG-UI desactivado.";
                    case JAPANESE -> "停止中：" + genie + " は AG-UI がオフの状態で起動しました。";
                    case CHINESE -> "未运行：" + genie + " 启动时 AG-UI 是关闭的。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Not running: " + genie + " woke with AG-UI off.";
                case GERMAN -> "Läuft nicht: " + genie + " ist mit ausgeschaltetem AG-UI aufgewacht.";
                case SPANISH -> "No está en marcha: " + genie + " despertó con AG-UI desactivado.";
                case JAPANESE -> "停止中：" + genie + " は AG-UI がオフの状態で目覚めました。";
                case CHINESE -> "未运行：" + genie + " 醒来时 AG-UI 是关闭的。";
            };
        }

        public String NOT_RUNNING_YET_IT_IS_WAKING(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Not running yet: " + genie + " is starting.";
                    case GERMAN -> "Läuft noch nicht: " + genie + " startet gerade.";
                    case SPANISH -> "Aún no está en marcha: " + genie + " se está iniciando.";
                    case JAPANESE -> "まだ起動していません：" + genie + " を起動しています。";
                    case CHINESE -> "尚未运行：" + genie + " 正在启动。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Not running yet: " + genie + " is waking.";
                case GERMAN -> "Läuft noch nicht: " + genie + " wacht gerade auf.";
                case SPANISH -> "Aún no está en marcha: " + genie + " está despertando.";
                case JAPANESE -> "まだ起動していません：" + genie + " は目覚めるところです。";
                case CHINESE -> "尚未运行：" + genie + " 正在醒来。";
            };
        }

        /// The AG-UI server runs with other settings than the lamp's file has, as after the file was
        /// changed by hand.
        public String IT_RUNS_OTHER_SETTINGS_THAN_THESE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The server runs with the settings " + genie + " started with, which differ from these: the lamp's file changed since. These take effect when " + genie + " starts next.";
                    case GERMAN -> "Der Server läuft mit den Einstellungen, mit denen " + genie + " gestartet ist, und die weichen von diesen ab: Die Datei der Lampe hat sich seitdem geändert. Diese gelten, wenn " + genie + " das nächste Mal startet.";
                    case SPANISH -> "El servidor funciona con los ajustes con los que se inició " + genie + ", que no son estos: el archivo de la lámpara cambió desde entonces. Estos se aplican cuando " + genie + " se inicie la próxima vez.";
                    case JAPANESE -> "サーバーは " + genie + " の起動時の設定で動いており、ここに表示された設定とは異なります。その後ランプのファイルが変更されました。この設定は " + genie + " が次に起動したときに有効になります。";
                    case CHINESE -> "服务器正在使用 " + genie + " 启动时的设置运行，与这里的设置不同：灯的文件此后被修改过。这些设置将在 " + genie + " 下次启动时生效。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The server runs with the settings " + genie + " woke with, which differ from these: the lamp's file changed since. These take effect when " + genie + " wakes next.";
                case GERMAN -> "Der Server läuft mit den Einstellungen, mit denen " + genie + " aufgewacht ist, und die weichen von diesen ab: Die Datei der Lampe hat sich seitdem geändert. Diese gelten, wenn " + genie + " das nächste Mal aufwacht.";
                case SPANISH -> "El servidor funciona con los ajustes con los que despertó " + genie + ", que no son estos: el archivo de la lámpara cambió desde entonces. Estos se aplican cuando " + genie + " despierte la próxima vez.";
                case JAPANESE -> "サーバーは " + genie + " が目覚めたときの設定で動いており、ここに表示された設定とは異なります。その後ランプのファイルが変更されました。この設定は " + genie + " が次に目覚めたときに有効になります。";
                case CHINESE -> "服务器正在使用 " + genie + " 醒来时的设置运行，与这里的设置不同：灯的文件此后被修改过。这些设置将在 " + genie + " 下次醒来时生效。";
            };
        }

        public String RECENT_CHAT_APPS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "RECENT CHAT APPS";
                case GERMAN -> "LETZTE CHAT-APPS";
                case SPANISH -> "APPS DE CHAT RECIENTES";
                case JAPANESE -> "最近のチャットアプリ";
                case CHINESE -> "最近的聊天应用";
            };
        }

        public String NO_CHAT_APP_HAS_REACHED_IT_SINCE_IT_WOKE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "No chat app has reached " + genie + " since it started.";
                    case GERMAN -> "Seit " + genie + " gestartet ist, hat sich keine Chat-App gemeldet.";
                    case SPANISH -> "Ninguna app de chat ha llegado a " + genie + " desde que se inició.";
                    case JAPANESE -> genie + " の起動後、チャットアプリからの接続はありません。";
                    case CHINESE -> "自 " + genie + " 启动后，还没有聊天应用连接过。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "No chat app has reached " + genie + " since it woke.";
                case GERMAN -> "Seit " + genie + " aufgewacht ist, hat sich keine Chat-App gemeldet.";
                case SPANISH -> "Ninguna app de chat ha llegado a " + genie + " desde que despertó.";
                case JAPANESE -> genie + " が目覚めてから、チャットアプリからの接続はありません。";
                case CHINESE -> "自 " + genie + " 醒来后，还没有聊天应用连接过。";
            };
        }

        public String WHAT_CHAT_APPS_DID_SINCE_IT_WOKE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "What chat apps did since " + genie + " started, the latest first. A refused one tells you what to change.";
                    case GERMAN -> "Was Chat-Apps getan haben, seit " + genie + " gestartet ist, das Neueste zuerst. Eine abgewiesene sagt dir, was du ändern musst.";
                    case SPANISH -> "Lo que hicieron las apps de chat desde que " + genie + " se inició, lo último primero. Una rechazada te dice qué cambiar.";
                    case JAPANESE -> genie + " の起動後のチャットアプリの接続です（新しい順）。拒否された接続は、何を変えればよいかを示します。";
                    case CHINESE -> "自 " + genie + " 启动后聊天应用的连接，最新的在前。被拒绝的连接会告诉你需要修改什么。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "What chat apps did since " + genie + " woke, the latest first. A refused one tells you what to change.";
                case GERMAN -> "Was Chat-Apps getan haben, seit " + genie + " aufgewacht ist, das Neueste zuerst. Eine abgewiesene sagt dir, was du ändern musst.";
                case SPANISH -> "Lo que hicieron las apps de chat desde que " + genie + " despertó, lo último primero. Una rechazada te dice qué cambiar.";
                case JAPANESE -> genie + " が目覚めてからのチャットアプリの接続です（新しい順）。拒否された接続は、何を変えればよいかを示します。";
                case CHINESE -> "自 " + genie + " 醒来后聊天应用的连接，最新的在前。被拒绝的连接会告诉你需要修改什么。";
            };
        }

        public String A_PROGRAM_WITHOUT_A_NAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A program without a name";
                case GERMAN -> "Ein Programm ohne Namen";
                case SPANISH -> "Un programa sin nombre";
                case JAPANESE -> "名前のないプログラム";
                case CHINESE -> "未命名的程序";
            };
        }

        /// A chat app the server took, with the token whose SHA-256 begins with `token`.
        public String CONNECTED_WITH_THE_TOKEN(String token) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Connected, with the token " + token + "…";
                case GERMAN -> "Verbunden, mit dem Token " + token + "…";
                case SPANISH -> "Conectada, con el token " + token + "…";
                case JAPANESE -> "接続済み（トークン " + token + "…）";
                case CHINESE -> "已连接，使用令牌 " + token + "…";
            };
        }

        public String REFUSED_IT_SENT_NO_TOKEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refused: it sent no token";
                case GERMAN -> "Abgewiesen: Sie hat kein Token geschickt";
                case SPANISH -> "Rechazada: no envió ningún token";
                case JAPANESE -> "拒否：トークンが送られていません";
                case CHINESE -> "已拒绝：它没有发送令牌";
            };
        }

        /// A chat app the AG-UI server refused, as its token is none of those of the genie.
        public String CONNECTED_AS(String username) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Connected as " + username;
                case GERMAN -> "Verbunden als " + username;
                case SPANISH -> "Conectada como " + username;
                case JAPANESE -> username + " として接続済み";
                case CHINESE -> "已以 " + username + " 的身份连接";
            };
        }

        public String REFUSED_TOO_MANY_WRONG_TOKENS_FROM_ITS_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refused: too many wrong tokens from its address; it waits a minute";
                case GERMAN -> "Abgewiesen: zu viele falsche Tokens von seiner Adresse; es wartet eine Minute";
                case SPANISH -> "Rechazada: demasiados tokens erróneos desde su dirección; espera un minuto";
                case JAPANESE -> "拒否：そのアドレスから間違ったトークンが多すぎます。1 分待ちます";
                case CHINESE -> "已拒绝：来自其地址的错误令牌过多；需等待一分钟";
            };
        }

        public String REFUSED_A_TOKEN_IT_DOES_NOT_KNOW(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refused: a token " + genie + " does not know";
                case GERMAN -> "Abgewiesen: ein Token, das " + genie + " nicht kennt";
                case SPANISH -> "Rechazada: un token que " + genie + " no conoce";
                case JAPANESE -> "拒否：" + genie + " が知らないトークンです";
                case CHINESE -> "已拒绝：" + genie + " 不认识这个令牌";
            };
        }

        public String REFUSED_THE_WEB_PAGE_MAY_NOT_USE_IT(String origin) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refused: the web page " + origin + " may not use it";
                case GERMAN -> "Abgewiesen: Die Webseite " + origin + " darf ihn nicht nutzen";
                case SPANISH -> "Rechazada: la página web " + origin + " no puede usarlo";
                case JAPANESE -> "拒否：Web ページ " + origin + " は使用を許可されていません";
                case CHINESE -> "已拒绝：网页 " + origin + " 不允许使用它";
            };
        }

        public String REFUSED_ADDRESSED_TO_A_NAME_IT_DOES_NOT_ANSWER_TO(String host) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refused: addressed to " + host + ", a name it does not answer to";
                case GERMAN -> "Abgewiesen: an " + host + " gerichtet, einen Namen, auf den er nicht antwortet";
                case SPANISH -> "Rechazada: dirigida a " + host + ", un nombre al que no responde";
                case JAPANESE -> "拒否：宛先 " + host + " は応答しない名前です";
                case CHINESE -> "已拒绝：发往 " + host + "，它不响应这个名称";
            };
        }

        /// What a new token's link says first while it serves from anywhere: the lamp's address and the token, shown until the user leaves the page.
        public String SCAN_THE_CODE_WITH_YOUR_PHONE_OR_PASTE_THE_LINK() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Scan the QR code with the chat app on your phone, or paste the link into its address field: it holds the lamp's address and the new token. It is shown until you leave this page.";
                    case GERMAN -> "Scann den QR-Code mit der Chat-App auf deinem Handy, oder füg den Link in ihr Adressfeld ein: Er enthält die Adresse der Lampe und das neue Token. Er wird gezeigt, bis du diese Seite verlässt.";
                    case SPANISH -> "Escanea el código QR con la app de chat de tu móvil, o pega el enlace en su campo de dirección: contiene la dirección de la lámpara y el token nuevo. Se muestra hasta que salgas de esta página.";
                    case JAPANESE -> "スマートフォンのチャットアプリで QR コードを読み取るか、リンクをアドレス欄に貼り付けてください。ランプのアドレスと新しいトークンが含まれています。このページを離れるまで表示されます。";
                    case CHINESE -> "用手机上的聊天应用扫描二维码，或把链接粘贴到它的地址栏：其中包含灯的地址和新令牌。在你离开此页面之前会一直显示。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Scan the QR code with the chat app on your phone, or paste the link into its address field: it holds the lamp's address and the new token. It is shown until you leave this page.";
                case GERMAN -> "Scann den QR-Code mit der Chat-App auf deinem Handy, oder füg den Link in ihr Adressfeld ein: Er enthält die Adresse der Lampe und das neue Token. Er wird gezeigt, bis du diese Seite verlässt.";
                case SPANISH -> "Escanea el código QR con la app de chat de tu móvil, o pega el enlace en su campo de dirección: contiene la dirección de la lámpara y el token nuevo. Se muestra hasta que salgas de esta página.";
                case JAPANESE -> "スマートフォンのチャットアプリで QR コードを読み取るか、リンクをアドレス欄に貼り付けてください。ランプのアドレスと新しいトークンが含まれています。このページを離れるまで表示されます。";
                case CHINESE -> "用手机上的聊天应用扫描二维码，或把链接粘贴到它的地址栏：其中包含灯的地址和新令牌。在你离开此页面之前会一直显示。";
            };
        }

        public String PASTE_THE_LINK_INTO_THE_CHAT_APPS_ADDRESS_FIELD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Paste this link into the chat app's address field: it holds the address and the new token, and sets the app up in one go. Copy it before you save.";
                case GERMAN -> "Füg diesen Link in das Adressfeld der Chat-App ein: Er enthält die Adresse und das neue Token und richtet die App in einem Schritt ein. Kopier ihn vor dem Speichern.";
                case SPANISH -> "Pega este enlace en el campo de dirección de la app de chat: contiene la dirección y el token nuevo, y configura la app de una vez. Cópialo antes de guardar.";
                case JAPANESE -> "このリンクをチャットアプリのアドレス欄に貼り付けてください。アドレスと新しいトークンが含まれていて、一度でアプリを設定できます。保存する前にコピーしてください。";
                case CHINESE -> "把这个链接粘贴到聊天应用的地址栏：它包含地址和新令牌，一步就能设置好应用。请在保存之前复制它。";
            };
        }

        public String COPY_THE_LINK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Copy the link";
                case GERMAN -> "Link kopieren";
                case SPANISH -> "Copiar el enlace";
                case JAPANESE -> "リンクをコピー";
                case CHINESE -> "复制链接";
            };
        }

        public String SHOW_THE_CODE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Show the setup QR code";
                case GERMAN -> "Einrichtungs-QR-Code zeigen";
                case SPANISH -> "Mostrar el código QR de configuración";
                case JAPANESE -> "設定用 QR コードを表示";
                case CHINESE -> "显示设置二维码";
            };
        }

        public String HIDE_THE_CODE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Hide the QR code";
                case GERMAN -> "QR-Code verbergen";
                case SPANISH -> "Ocultar el código QR";
                case JAPANESE -> "QR コードを隠す";
                case CHINESE -> "隐藏二维码";
            };
        }

        public String ADDRESS_IN_THE_LINK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Address in the link";
                case GERMAN -> "Adresse im Link";
                case SPANISH -> "Dirección del enlace";
                case JAPANESE -> "リンク内のアドレス";
                case CHINESE -> "链接中的地址";
            };
        }

        public String THE_TOKEN_ALONE_FOR_A_CHAT_APP_THAT_ASKS_FOR_IT_SEPARATELY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The token alone, for a chat app that asks for the address and the token separately.";
                case GERMAN -> "Nur das Token, für eine Chat-App, die Adresse und Token getrennt abfragt.";
                case SPANISH -> "Solo el token, para una app de chat que pide la dirección y el token por separado.";
                case JAPANESE -> "アドレスとトークンを別々に入力するチャットアプリ用の、トークンだけです。";
                case CHINESE -> "仅令牌，适用于分别要求填写地址和令牌的聊天应用。";
            };
        }

        public String ADVANCED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Advanced";
                case GERMAN -> "Erweitert";
                case SPANISH -> "Avanzado";
                case JAPANESE -> "詳細設定";
                case CHINESE -> "高级";
            };
        }

        /// What the folded Advanced part holds, beside its button.
        public String WEB_PAGES_AND_NAMES_ONLY_FOR_BROWSERS_AND_PROXIES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Web pages that may use it, and the names it answers to. Most chat apps need neither.";
                case GERMAN -> "Webseiten, die ihn nutzen dürfen, und die Namen, auf die er antwortet. Die meisten Chat-Apps brauchen beides nicht.";
                case SPANISH -> "Páginas web que pueden usarlo y nombres a los que responde. La mayoría de las apps de chat no necesitan ninguno.";
                case JAPANESE -> "使用できる Web ページと、応答する名前です。ほとんどのチャットアプリにはどちらも不要です。";
                case CHINESE -> "可以使用它的网页，以及它响应的名称。大多数聊天应用都用不到。";
            };
        }

        public String HOW_CHAT_APPS_REACH_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "How chat apps reach it";
                case GERMAN -> "Wie Chat-Apps ihn erreichen";
                case SPANISH -> "Cómo lo alcanzan las apps de chat";
                case JAPANESE -> "チャットアプリからの接続のしくみ";
                case CHINESE -> "聊天应用如何连接它";
            };
        }

        public String A_CHAT_APP_THE_ADDRESS_A_TOKEN_IT_ANSWERS(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A chat app  →  http://address:port  →  a token  →  " + genie + " answers";
                case GERMAN -> "Eine Chat-App  →  http://Adresse:Port  →  ein Token  →  " + genie + " antwortet";
                case SPANISH -> "Una app de chat  →  http://dirección:puerto  →  un token  →  " + genie + " responde";
                case JAPANESE -> "チャットアプリ  →  http://アドレス:ポート  →  トークン  →  " + genie + " が応答";
                case CHINESE -> "聊天应用  →  http://地址:端口  →  令牌  →  " + genie + " 回答";
            };
        }

        public String ON_THIS_COMPUTER_IT_LISTENS_ON_127_0_0_1() {
            return switch (lang.spoken()) {
                case ENGLISH -> "On this computer: the server listens on 127.0.0.1, the address by which this computer reaches itself. Only programs on this computer reach it, such as a chat app or a browser here.";
                case GERMAN -> "Auf diesem Rechner: Der Server lauscht auf 127.0.0.1, der Adresse, unter der dieser Rechner sich selbst erreicht. Nur Programme auf diesem Rechner erreichen ihn, etwa eine Chat-App oder ein Browser hier.";
                case SPANISH -> "En este ordenador: el servidor escucha en 127.0.0.1, la dirección con la que este ordenador se alcanza a sí mismo. Solo lo alcanzan los programas de este ordenador, como una app de chat o un navegador.";
                case JAPANESE -> "このコンピューターで：サーバーは 127.0.0.1（このコンピューターが自分自身に届くアドレス）で待ち受けます。届くのは、このコンピューター上のチャットアプリやブラウザーなどのプログラムだけです。";
                case CHINESE -> "在这台计算机上：服务器在 127.0.0.1 上监听，这是这台计算机访问自己的地址。只有这台计算机上的程序能连接到它，比如这里的聊天应用或浏览器。";
            };
        }

        public String OPEN_IT_LISTENS_ON_EVERY_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Open to other machines: it listens on every address of this computer, so a phone or another computer reaches it too, through your network or a tunnel.";
                case GERMAN -> "Offen für andere Rechner: Er lauscht auf jeder Adresse dieses Rechners, also erreicht ihn auch ein Handy oder ein anderer Rechner, über dein Netzwerk oder einen Tunnel.";
                case SPANISH -> "Abierto a otras máquinas: escucha en todas las direcciones de este ordenador, así que también lo alcanza un móvil u otro ordenador, a través de tu red o de un túnel.";
                case JAPANESE -> "他のマシンに公開：このコンピューターのすべてのアドレスで待ち受けるので、スマートフォンや別のコンピューターからも、ネットワークやトンネル経由で届きます。";
                case CHINESE -> "对其他机器开放：它在这台计算机的所有地址上监听，所以手机或其他计算机也能通过你的网络或隧道连接到它。";
            };
        }

        public String IT_SPEAKS_PLAIN_HTTP_NOT_HTTPS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The server speaks plain HTTP, never HTTPS: an address that begins with https:// does not reach it. On this computer that is safe. For other machines, put a reverse proxy in front of it, such as Caddy or nginx, or a tunnel that brings HTTPS, and give the chat app the proxy's https:// address.";
                case GERMAN -> "Der Server spricht einfaches HTTP, nie HTTPS: Eine Adresse, die mit https:// beginnt, erreicht ihn nicht. Auf diesem Rechner ist das sicher. Für andere Rechner setz einen Reverse-Proxy davor, etwa Caddy oder nginx, oder einen Tunnel, der HTTPS mitbringt, und gib der Chat-App die https://-Adresse des Proxys.";
                case SPANISH -> "El servidor habla HTTP sin cifrar, nunca HTTPS: una dirección que empieza por https:// no lo alcanza. En este ordenador es seguro. Para otras máquinas, pon delante un proxy inverso, como Caddy o nginx, o un túnel que aporte HTTPS, y da a la app de chat la dirección https:// del proxy.";
                case JAPANESE -> "サーバーは暗号化なしの HTTP だけを話し、HTTPS は話しません。https:// で始まるアドレスでは届きません。このコンピューター内なら安全です。他のマシンから使うには、Caddy や nginx などのリバースプロキシ、または HTTPS を提供するトンネルを前に置き、チャットアプリにはプロキシの https:// アドレスを渡してください。";
                case CHINESE -> "服务器只使用不加密的 HTTP，从不使用 HTTPS：以 https:// 开头的地址连不上它。在这台计算机上这是安全的。若要让其他机器使用，请在它前面放一个反向代理（如 Caddy 或 nginx），或一个提供 HTTPS 的隧道，并把代理的 https:// 地址给聊天应用。";
            };
        }

        public String EVERY_REQUEST_NEEDS_ONE_OF_THE_TOKENS(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every request needs one of the tokens below. Whoever holds one can do what " + genie + " can do.";
                case GERMAN -> "Jede Anfrage braucht eines der Tokens unten. Wer eines hat, kann alles, was " + genie + " kann.";
                case SPANISH -> "Cada petición necesita uno de los tokens de abajo. Quien tenga uno puede hacer lo que " + genie + " puede hacer.";
                case JAPANESE -> "すべてのリクエストには下のトークンのどれかが必要です。トークンを持つ人は " + genie + " にできることを何でもできます。";
                case CHINESE -> "每个请求都需要下面的某个令牌。持有令牌的人可以做 " + genie + " 能做的任何事。";
            };
        }

        public String WHAT_A_WEB_PAGES_ORIGIN_IS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What a web page's origin is";
                case GERMAN -> "Was der Ursprung einer Webseite ist";
                case SPANISH -> "Qué es el origen de una página web";
                case JAPANESE -> "Web ページのオリジンとは";
                case CHINESE -> "什么是网页的来源";
            };
        }

        public String WHEN_YOU_NEED_THIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHEN YOU NEED THIS";
                case GERMAN -> "WANN DU DAS BRAUCHST";
                case SPANISH -> "CUÁNDO LO NECESITAS";
                case JAPANESE -> "必要になるとき";
                case CHINESE -> "什么时候需要";
            };
        }

        public String ONLY_FOR_A_CHAT_APP_THAT_IS_A_WEB_PAGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Only for a chat app that is a web page in a browser. Apps on a computer or a phone, and scripts, need nothing here.";
                case GERMAN -> "Nur für eine Chat-App, die eine Webseite im Browser ist. Apps auf einem Rechner oder Handy und Skripte brauchen hier nichts.";
                case SPANISH -> "Solo para una app de chat que es una página web en un navegador. Las apps de un ordenador o un móvil, y los scripts, no necesitan nada aquí.";
                case JAPANESE -> "ブラウザーで動く Web ページのチャットアプリのときだけです。コンピューターやスマートフォンのアプリ、スクリプトには何も要りません。";
                case CHINESE -> "只有当聊天应用是浏览器中的网页时才需要。电脑或手机上的应用以及脚本都不需要在这里填写。";
            };
        }

        public String AN_ORIGIN_IS_THE_BEGINNING_OF_AN_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A web page's origin is the beginning of its address: the scheme, the host name and the port, if there is one, such as https://chat.example.com or http://localhost:5173. No path, and no / at the end.";
                case GERMAN -> "Der Ursprung einer Webseite ist der Anfang ihrer Adresse: Schema, Hostname und, falls vorhanden, Port, etwa https://chat.example.com oder http://localhost:5173. Kein Pfad und kein / am Ende.";
                case SPANISH -> "El origen de una página web es el principio de su dirección: el esquema, el nombre del host y el puerto, si lo hay, como https://chat.example.com o http://localhost:5173. Sin ruta, y sin / al final.";
                case JAPANESE -> "Web ページのオリジンとは、アドレスの先頭部分（スキーム、ホスト名、あればポート）です。例：https://chat.example.com、http://localhost:5173。パスや末尾の / は付けません。";
                case CHINESE -> "网页的来源是其地址的开头部分：协议、主机名和端口（如果有），例如 https://chat.example.com 或 http://localhost:5173。不含路径，末尾也没有 /。";
            };
        }

        public String A_BROWSER_NAMES_THE_ORIGIN_OF_EVERY_PAGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A browser tells the server the origin of every page that sends it a request, and the page cannot change that. The server refuses pages from an origin not listed here, even with a token: so a page that got hold of a token still cannot use it from your browser.";
                case GERMAN -> "Ein Browser nennt dem Server den Ursprung jeder Seite, die ihm eine Anfrage schickt, und die Seite kann das nicht ändern. Der Server weist Seiten ab, deren Ursprung hier nicht steht, auch mit Token: So kann eine Seite, die an ein Token gekommen ist, es trotzdem nicht aus deinem Browser nutzen.";
                case SPANISH -> "Un navegador le dice al servidor el origen de cada página que le envía una petición, y la página no puede cambiarlo. El servidor rechaza las páginas de un origen que no esté aquí, aunque traigan un token: así, una página que consiguió un token no puede usarlo desde tu navegador.";
                case JAPANESE -> "ブラウザーは、リクエストを送るすべてのページのオリジンをサーバーに伝え、ページはそれを変えられません。サーバーは、ここにないオリジンのページを、トークンがあっても拒否します。そのため、トークンを手に入れたページでも、あなたのブラウザーからは使えません。";
                case CHINESE -> "浏览器会把发送请求的每个网页的来源告诉服务器，网页无法更改它。服务器会拒绝来源不在这里的网页，即使带着令牌也一样：这样，拿到令牌的网页也无法在你的浏览器里使用它。";
            };
        }

        public String THIS_IS_NOT_THE_SERVERS_OWN_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "This is not the server's own address: that one goes into the chat app.";
                case GERMAN -> "Das ist nicht die Adresse des Servers selbst: Die kommt in die Chat-App.";
                case SPANISH -> "Esta no es la dirección del propio servidor: esa va en la app de chat.";
                case JAPANESE -> "これはサーバー自身のアドレスではありません。そちらはチャットアプリに入力します。";
                case CHINESE -> "这不是服务器自己的地址：那个地址要填在聊天应用里。";
            };
        }

        public String WHAT_THESE_NAMES_ARE_FOR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "What these names are for";
                case GERMAN -> "Wofür diese Namen sind";
                case SPANISH -> "Para qué sirven estos nombres";
                case JAPANESE -> "これらの名前の用途";
                case CHINESE -> "这些名称的用途";
            };
        }

        public String ONLY_WHEN_IT_IS_REACHED_UNDER_A_NAME_OF_ITS_OWN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Only when a reverse proxy, or another machine, reaches the server under a name of its own, such as agent.example.com.";
                case GERMAN -> "Nur wenn ein Reverse-Proxy oder ein anderer Rechner den Server unter einem eigenen Namen erreicht, etwa agent.example.com.";
                case SPANISH -> "Solo cuando un proxy inverso, u otra máquina, alcanza el servidor con un nombre propio, como agent.example.com.";
                case JAPANESE -> "リバースプロキシや別のマシンが、agent.example.com のような独自の名前でサーバーに接続するときだけです。";
                case CHINESE -> "只有当反向代理或其他机器用自己的名称（如 agent.example.com）连接服务器时才需要。";
            };
        }

        public String EVERY_REQUEST_NAMES_THE_HOST_IT_IS_ADDRESSED_TO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every request names the host it is addressed to. The server answers localhost, 127.0.0.1 and [::1], and the names listed here, and refuses any other: so a web page that points a name of its own at this computer cannot talk to it.";
                case GERMAN -> "Jede Anfrage nennt den Host, an den sie gerichtet ist. Der Server antwortet localhost, 127.0.0.1 und [::1] und den Namen hier, und weist jeden anderen ab: So kann eine Webseite, die einen eigenen Namen auf diesen Rechner zeigen lässt, nicht mit ihm sprechen.";
                case SPANISH -> "Cada petición nombra el host al que va dirigida. El servidor responde a localhost, 127.0.0.1 y [::1], y a los nombres de aquí, y rechaza cualquier otro: así, una página web que apunta un nombre propio a este ordenador no puede hablar con él.";
                case JAPANESE -> "すべてのリクエストは宛先のホスト名を示します。サーバーが応答するのは localhost、127.0.0.1、[::1] と、ここにある名前だけで、それ以外は拒否します。そのため、独自の名前をこのコンピューターに向けた Web ページはサーバーと話せません。";
                case CHINESE -> "每个请求都会说明它发往哪个主机。服务器只响应 localhost、127.0.0.1、[::1] 以及这里列出的名称，其他一律拒绝：这样，把自己的名称指向这台计算机的网页也无法与它通信。";
            };
        }

        public String WRITE_THE_HOST_NAME_ALONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Write the host name alone: no https://, no port, no path.";
                case GERMAN -> "Schreib nur den Hostnamen: kein https://, kein Port, kein Pfad.";
                case SPANISH -> "Escribe solo el nombre del host: sin https://, sin puerto y sin ruta.";
                case JAPANESE -> "ホスト名だけを書いてください。https://、ポート、パスは付けません。";
                case CHINESE -> "只写主机名：不要 https://，不要端口，也不要路径。";
            };
        }
    }

    /// The words of a genie's notifications: what its lamp asked the user and told them, what
    /// went wrong in Genies, and its log.
    public record NotificationsPage(Lang lang) {
        public String NOTIFICATIONS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Notifications";
                case GERMAN -> "Benachrichtigungen";
                case SPANISH -> "Notificaciones";
                case JAPANESE -> "通知";
                case CHINESE -> "通知";
            };
        }

        public String WHAT_THE_LAMP_ASKED_AND_TOLD_YOU(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "What " + genie + "'s lamp asked you and told you, and what went on inside Oillamp - GUI.";
                    case GERMAN -> "Was die Lampe von " + genie + " dich gefragt und dir gesagt hat, und was in Oillamp - GUI vor sich ging.";
                    case SPANISH -> "Lo que la lámpara de " + genie + " te preguntó y te contó, y lo que pasó dentro de Oillamp - GUI.";
                    case JAPANESE -> genie + " のランプがあなたに尋ねたこと、伝えたこと、そして Oillamp - GUI の中で起きたことです。";
                    case CHINESE -> genie + " 的灯问过你什么、告诉过你什么，以及 Oillamp - GUI 内部发生了什么。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "What " + genie + "'s lamp asked you and told you, and what went on inside Genies.";
                case GERMAN -> "Was die Lampe von " + genie + " dich gefragt und dir gesagt hat, und was in Genies vor sich ging.";
                case SPANISH -> "Lo que la lámpara de " + genie + " te preguntó y te contó, y lo que pasó dentro de Genies.";
                case JAPANESE -> genie + " のランプがあなたに尋ねたこと、伝えたこと、そして Genies の中で起きたことです。";
                case CHINESE -> genie + " 的灯问过你什么、告诉过你什么，以及 Genies 内部发生了什么。";
            };
        }

        public String ASKED_OF_YOU() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Asked of you";
                case GERMAN -> "Fragen an dich";
                case SPANISH -> "Preguntas para ti";
                case JAPANESE -> "あなたへの質問";
                case CHINESE -> "问你的事";
            };
        }

        public String NOTHING_WAS_ASKED_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing was asked yet.";
                case GERMAN -> "Bisher wurde nichts gefragt.";
                case SPANISH -> "Aún no se ha preguntado nada.";
                case JAPANESE -> "まだ何も尋ねられていません。";
                case CHINESE -> "还没有问过任何事。";
            };
        }

        public String FROM_THE_LAMP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "From the lamp";
                    case GERMAN -> "Von der Lampe";
                    case SPANISH -> "De la lámpara";
                    case JAPANESE -> "ランプから";
                    case CHINESE -> "来自灯";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "From the lamp";
                case GERMAN -> "Von der Lampe";
                case SPANISH -> "De la lámpara";
                case JAPANESE -> "ランプから";
                case CHINESE -> "来自灯";
            };
        }

        public String NOTHING_WAS_REPORTED_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing was reported yet.";
                case GERMAN -> "Bisher wurde nichts gemeldet.";
                case SPANISH -> "Aún no se ha informado nada.";
                case JAPANESE -> "まだ何も報告されていません。";
                case CHINESE -> "还没有任何报告。";
            };
        }

        public String INSIDE_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Inside Oillamp - GUI";
                    case GERMAN -> "In Oillamp - GUI";
                    case SPANISH -> "Dentro de Oillamp - GUI";
                    case JAPANESE -> "Oillamp - GUI の内部";
                    case CHINESE -> "Oillamp - GUI 内部";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Inside Genies";
                case GERMAN -> "In Genies";
                case SPANISH -> "Dentro de Genies";
                case JAPANESE -> "Genies の内部";
                case CHINESE -> "Genies 内部";
            };
        }

        public String NOTHING_WENT_WRONG() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing went wrong.";
                case GERMAN -> "Nichts ist schiefgelaufen.";
                case SPANISH -> "Nada salió mal.";
                case JAPANESE -> "問題は起きていません。";
                case CHINESE -> "没有出错。";
            };
        }

        public String CLEAR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Clear";
                case GERMAN -> "Leeren";
                case SPANISH -> "Vaciar";
                case JAPANESE -> "クリア";
                case CHINESE -> "清空";
            };
        }

        public String REMOVE_ALL_BUT_THE_QUESTIONS_STILL_WAITING_FOR_YOUR_ANSWER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove all of these, but the questions still waiting for your answer";
                case GERMAN -> "Alle entfernen, außer den Fragen, die noch auf deine Antwort warten";
                case SPANISH -> "Quitar todo, salvo las preguntas que aún esperan tu respuesta";
                case JAPANESE -> "まだ回答を待っている質問以外をすべて削除します";
                case CHINESE -> "移除全部，仍在等你回答的问题除外";
            };
        }

        public String REMOVE_WHAT_WENT_WRONG_THE_ERROR_LOG_KEEPS_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove what went wrong from here; the error log keeps it";
                case GERMAN -> "Entfernt, was schiefgelaufen ist, von hier; das Fehlerprotokoll behält es";
                case SPANISH -> "Quita de aquí lo que salió mal; el registro de errores lo conserva";
                case JAPANESE -> "ここから削除します。エラーログには残ります";
                case CHINESE -> "从这里移除出错记录；错误日志会保留它们";
            };
        }

        public String REMOVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove";
                case GERMAN -> "Entfernen";
                case SPANISH -> "Quitar";
                case JAPANESE -> "削除";
                case CHINESE -> "移除";
            };
        }

        public String CLICK_TO_SHOW_OR_HIDE_THE_DETAILS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to show or hide the details";
                case GERMAN -> "Klicken, um die Details zu zeigen oder auszublenden";
                case SPANISH -> "Haz clic para mostrar u ocultar los detalles";
                case JAPANESE -> "クリックで詳細を表示・非表示";
                case CHINESE -> "点击显示或隐藏详情";
            };
        }

        public String ASKED_YOU(String what) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Asked you: " + what;
                case GERMAN -> "Hat dich gefragt: " + what;
                case SPANISH -> "Te preguntó: " + what;
                case JAPANESE -> "質問: " + what;
                case CHINESE -> "问你：" + what;
            };
        }

        public String ASKED_TO_PUBLISH_THE_WEB_SERVER_ON_PORT(int port) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Asked to publish the web server on port " + port;
                case GERMAN -> "Wollte den Webserver auf Port " + port + " veröffentlichen";
                case SPANISH -> "Pidió publicar el servidor web del puerto " + port;
                case JAPANESE -> "ポート " + port + " の Web サーバーの公開を求めました";
                case CHINESE -> "请求发布端口 " + port + " 上的网页服务器";
            };
        }

        public String LISTENS_ON_PORT_NOW_OPEN_TO_YOUR_BROWSER(int port) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Listens on port " + port + ", now open to your browser";
                case GERMAN -> "Lauscht auf Port " + port + ", jetzt offen für deinen Browser";
                case SPANISH -> "Escucha en el puerto " + port + ", ahora abierto a tu navegador";
                case JAPANESE -> "ポート " + port + " で待ち受け中、ブラウザーに開かれました";
                case CHINESE -> "正在端口 " + port + " 上监听，现已向你的浏览器开放";
            };
        }

        public String PORT_OPEN_TO_YOUR_BROWSER_AS_THE_LAMP_LISTS_IT(int port, String name) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Port " + port + " is open to your browser, as the lamp lists it for " + name;
                    case GERMAN -> "Port " + port + " ist offen für deinen Browser, wie die Lampe ihn für " + name + " vorsieht";
                    case SPANISH -> "El puerto " + port + " está abierto a tu navegador, como la lámpara lo indica para " + name;
                    case JAPANESE -> "ランプの設定どおり、" + name + " 用のポート " + port + " がブラウザーに開かれています";
                    case CHINESE -> "按照灯的设置，为 " + name + " 准备的端口 " + port + " 已向你的浏览器开放";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Port " + port + " is open to your browser, as the lamp lists it for " + name;
                case GERMAN -> "Port " + port + " ist offen für deinen Browser, wie die Lampe ihn für " + name + " vorsieht";
                case SPANISH -> "El puerto " + port + " está abierto a tu navegador, como la lámpara lo indica para " + name;
                case JAPANESE -> "ランプの設定どおり、" + name + " 用のポート " + port + " がブラウザーに開かれています";
                case CHINESE -> "按照神灯的设置，为 " + name + " 准备的端口 " + port + " 已向你的浏览器开放";
            };
        }

        public String THE_LINK_LEADS_TO_PORT_IN_THE_SANDBOX(String link, int port) {
            return switch (lang.spoken()) {
                case ENGLISH -> link + " leads to port " + port + " in the sandbox. Whatever listens there answers, if anything does.";
                case GERMAN -> link + " führt zu Port " + port + " in der Sandbox. Dort antwortet, was auf ihm lauscht, falls etwas lauscht.";
                case SPANISH -> link + " lleva al puerto " + port + " del sandbox. Responde lo que escuche allí, si es que algo escucha.";
                case JAPANESE -> link + " はサンドボックスのポート " + port + " につながります。そこで何かが待ち受けていれば、それが応答します。";
                case CHINESE -> link + " 通往沙箱中的端口 " + port + "。若有程序在那里监听，就由它应答。";
            };
        }

        public String THE_CHECKER_ALLOWED(String tool) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The checker allowed " + tool;
                case GERMAN -> "Das prüfende Modell hat " + tool + " erlaubt";
                case SPANISH -> "El modelo que juzga permitió " + tool;
                case JAPANESE -> "判断するモデルが " + tool + " を許可しました";
                case CHINESE -> "审核模型允许了 " + tool;
            };
        }

        public String THE_CHECKER_REFUSED(String tool) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The checker refused " + tool;
                case GERMAN -> "Das prüfende Modell hat " + tool + " abgelehnt";
                case SPANISH -> "El modelo que juzga rechazó " + tool;
                case JAPANESE -> "判断するモデルが " + tool + " を拒否しました";
                case CHINESE -> "审核模型拒绝了 " + tool;
            };
        }

        public String REFUSED_A_REQUEST_FOR(String tool) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A request for " + tool + " was refused";
                case GERMAN -> "Eine Anfrage für " + tool + " wurde abgelehnt";
                case SPANISH -> "Se rechazó una petición de " + tool;
                case JAPANESE -> tool + " へのリクエストが拒否されました";
                case CHINESE -> "对 " + tool + " 的请求被拒绝";
            };
        }

        public String WAITS_FOR_YOU() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Waits for you";
                case GERMAN -> "Wartet auf dich";
                case SPANISH -> "Te espera";
                case JAPANESE -> "回答待ち";
                case CHINESE -> "等你回答";
            };
        }

        public String ALLOWED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Allowed";
                case GERMAN -> "Erlaubt";
                case SPANISH -> "Permitido";
                case JAPANESE -> "許可";
                case CHINESE -> "已允许";
            };
        }

        public String REFUSED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Refused";
                case GERMAN -> "Abgelehnt";
                case SPANISH -> "Rechazado";
                case JAPANESE -> "拒否";
                case CHINESE -> "已拒绝";
            };
        }

        public String UNANSWERED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Unanswered";
                case GERMAN -> "Unbeantwortet";
                case SPANISH -> "Sin respuesta";
                case JAPANESE -> "未回答";
                case CHINESE -> "未回答";
            };
        }

        public String LINK_OPEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Link open";
                case GERMAN -> "Link offen";
                case SPANISH -> "Enlace abierto";
                case JAPANESE -> "リンク開通中";
                case CHINESE -> "链接已开放";
            };
        }

        public String LINK_GONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Link gone";
                case GERMAN -> "Link weg";
                case SPANISH -> "Enlace caducado";
                case JAPANESE -> "リンク無効";
                case CHINESE -> "链接已失效";
            };
        }

        public String WARNING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Warning";
                case GERMAN -> "Warnung";
                case SPANISH -> "Aviso";
                case JAPANESE -> "警告";
                case CHINESE -> "警告";
            };
        }

        public String SHOW_THE_LOG() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Show the log";
                case GERMAN -> "Protokoll zeigen";
                case SPANISH -> "Mostrar el registro";
                case JAPANESE -> "ログを表示";
                case CHINESE -> "显示日志";
            };
        }

        public String HIDE_THE_LOG() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Hide the log";
                case GERMAN -> "Protokoll ausblenden";
                case SPANISH -> "Ocultar el registro";
                case JAPANESE -> "ログを隠す";
                case CHINESE -> "隐藏日志";
            };
        }

        public String FILTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Filter…";
                case GERMAN -> "Filtern…";
                case SPANISH -> "Filtrar…";
                case JAPANESE -> "絞り込み…";
                case CHINESE -> "筛选…";
            };
        }

        public String WHAT_WAS_LOGGED_THE_LAST_LINES(int lines) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "What Oillamp - GUI, its libraries and the sandboxes' lamps logged: the last " + lines + " lines, the newest at the bottom.";
                    case GERMAN -> "Was Oillamp - GUI, seine Bibliotheken und die Lampen der Sandboxes protokolliert haben: die letzten " + lines + " Zeilen, die neuesten unten.";
                    case SPANISH -> "Lo que registraron Oillamp - GUI, sus bibliotecas y las lámparas de los sandboxes: las últimas " + lines + " líneas, las más nuevas abajo.";
                    case JAPANESE -> "Oillamp - GUI、そのライブラリ、サンドボックスのランプが記録したものです。最新 " + lines + " 行で、新しいものが下です。";
                    case CHINESE -> "Oillamp - GUI、它的库以及沙箱的灯记录的内容：最近 " + lines + " 行，最新的在最下面。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "What Genies, its libraries and the genies' lamps logged: the last " + lines + " lines, the newest at the bottom.";
                case GERMAN -> "Was Genies, seine Bibliotheken und die Lampen der Dschinns protokolliert haben: die letzten " + lines + " Zeilen, die neuesten unten.";
                case SPANISH -> "Lo que registraron Genies, sus bibliotecas y las lámparas de los genios: las últimas " + lines + " líneas, las más nuevas abajo.";
                case JAPANESE -> "Genies、そのライブラリ、ジーニーのランプが記録したものです。最新 " + lines + " 行で、新しいものが下です。";
                case CHINESE -> "Genies、它的库以及精灵的灯记录的内容：最近 " + lines + " 行，最新的在最下面。";
            };
        }

        public String NO_LINE_MATCHES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "No line matches.";
                case GERMAN -> "Keine Zeile passt.";
                case SPANISH -> "Ninguna línea coincide.";
                case JAPANESE -> "一致する行はありません。";
                case CHINESE -> "没有匹配的行。";
            };
        }

        public String SHOW_LINES_OF_THIS_LEVEL_AND_ABOVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Show the lines of this level and above";
                case GERMAN -> "Zeilen dieser Stufe und darüber zeigen";
                case SPANISH -> "Mostrar las líneas de este nivel y superiores";
                case JAPANESE -> "このレベル以上の行を表示";
                case CHINESE -> "显示此级别及以上的行";
            };
        }

    }

    /// The words of the settings every genie shares, and of the welcome above them while there
    /// are no genies.
    public record SettingsPage(Lang lang) {
        public String ASKING_FOR_THE_MODELS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Asking for the models…";
                case GERMAN -> "Frage nach den Modellen…";
                case SPANISH -> "Consultando los modelos…";
                case JAPANESE -> "モデルを問い合わせ中…";
                case CHINESE -> "正在查询模型…";
            };
        }

        public String EDEN_AI_OFFERS_NO_MODELS_IN_THE_EU_JUST_NOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Eden AI offers no models in the EU just now.";
                case GERMAN -> "Eden AI bietet in der EU gerade keine Modelle an.";
                case SPANISH -> "Eden AI no ofrece ahora mismo ningún modelo en la UE.";
                case JAPANESE -> "Eden AI は現在、EU でモデルを提供していません。";
                case CHINESE -> "Eden AI 目前在欧盟没有提供任何模型。";
            };
        }

        public String THE_MODEL_SERVER_OFFERS_NO_MODELS_YET_PULL_ONE_FIRST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The model server offers no models yet; pull one first, such as `ollama pull qwen2.5:7b`.";
                case GERMAN -> "Der Modellserver bietet noch keine Modelle an; lade zuerst eines, etwa mit `ollama pull qwen2.5:7b`.";
                case SPANISH -> "El servidor de modelos aún no ofrece ningún modelo; descarga uno primero, por ejemplo con `ollama pull qwen2.5:7b`.";
                case JAPANESE -> "モデルサーバーにはまだモデルがありません。先に `ollama pull qwen2.5:7b` などでモデルを取得してください。";
                case CHINESE -> "模型服务器还没有任何模型；请先拉取一个，例如 `ollama pull qwen2.5:7b`。";
            };
        }

        public String EDEN_AI_OFFERS_MODELS_IN_THE_EU(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count == 1 ? "Eden AI offers one model in the EU." : "Eden AI offers " + count + " models in the EU.";
                case GERMAN -> count == 1 ? "Eden AI bietet in der EU ein Modell an." : "Eden AI bietet in der EU " + count + " Modelle an.";
                case SPANISH -> count == 1 ? "Eden AI ofrece un modelo en la UE." : "Eden AI ofrece " + count + " modelos en la UE.";
                case JAPANESE -> "Eden AI は EU で " + count + " 個のモデルを提供しています。";
                case CHINESE -> "Eden AI 在欧盟提供 " + count + " 个模型。";
            };
        }

        public String THE_MODEL_SERVER_OFFERS_MODELS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count == 1 ? "The model server offers one model." : "The model server offers " + count + " models.";
                case GERMAN -> count == 1 ? "Der Modellserver bietet ein Modell an." : "Der Modellserver bietet " + count + " Modelle an.";
                case SPANISH -> count == 1 ? "El servidor de modelos ofrece un modelo." : "El servidor de modelos ofrece " + count + " modelos.";
                case JAPANESE -> "モデルサーバーには " + count + " 個のモデルがあります。";
                case CHINESE -> "模型服务器提供 " + count + " 个模型。";
            };
        }

        public String OLLAMA_IS_NOT_INSTALLED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama is not installed.";
                case GERMAN -> "Ollama ist nicht installiert.";
                case SPANISH -> "Ollama no está instalado.";
                case JAPANESE -> "Ollama はインストールされていません。";
                case CHINESE -> "未安装 Ollama。";
            };
        }

        public String OLLAMA_DID_NOT_START_WITHIN(long seconds, String log) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama did not start within " + seconds + " seconds. What it said is in " + log + ".";
                case GERMAN -> "Ollama ist nicht innerhalb von " + seconds + " Sekunden gestartet. Was es ausgegeben hat, steht in " + log + ".";
                case SPANISH -> "Ollama no arrancó en " + seconds + " segundos. Lo que dijo está en " + log + ".";
                case JAPANESE -> "Ollama が " + seconds + " 秒以内に起動しませんでした。出力は " + log + " にあります。";
                case CHINESE -> "Ollama 未能在 " + seconds + " 秒内启动。它的输出在 " + log + " 中。";
            };
        }

        public String OLLAMA_HAS_NO_MODEL_CALLED(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama has no model called " + model + ". Check its name on ollama.com/library.";
                case GERMAN -> "Ollama kennt kein Modell namens " + model + ". Prüfe den Namen auf ollama.com/library.";
                case SPANISH -> "Ollama no tiene ningún modelo llamado " + model + ". Comprueba el nombre en ollama.com/library.";
                case JAPANESE -> "Ollama には " + model + " という名前のモデルがありません。ollama.com/library で名前を確認してください。";
                case CHINESE -> "Ollama 没有名为 " + model + " 的模型。请在 ollama.com/library 上核对名称。";
            };
        }

        public String OLLAMA_COULD_NOT_DOWNLOAD(String model, String said) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama could not download " + model + ": " + said;
                case GERMAN -> "Ollama konnte " + model + " nicht herunterladen: " + said;
                case SPANISH -> "Ollama no pudo descargar " + model + ": " + said;
                case JAPANESE -> "Ollama は " + model + " をダウンロードできませんでした：" + said;
                case CHINESE -> "Ollama 无法下载 " + model + "：" + said;
            };
        }

        public String THE_DOWNLOAD_BROKE_OFF_AND_WHAT_ARRIVED_IS_KEPT(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The download of " + model + " broke off. What arrived is kept: get it again to go on from there.";
                case GERMAN -> "Der Download von " + model + " ist abgebrochen. Was schon da ist, bleibt: Lade es noch einmal, dann geht es dort weiter.";
                case SPANISH -> "La descarga de " + model + " se interrumpió. Lo que llegó se conserva: descárgalo de nuevo para continuar desde ahí.";
                case JAPANESE -> model + " のダウンロードが途中で切れました。届いた分は残っています。もう一度取得すると続きから始まります。";
                case CHINESE -> model + " 的下载中断了。已下载的部分会保留：再次获取即可继续。";
            };
        }

        public String CANNOT_USE_TOOLS_SO_A_GENIE_COULD_NOT_WORK_WITH_IT(String model) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> model + " cannot use tools, so an agent could not work with it. Choose a model that can: Oillamp - GUI suggests some, and ollama.com/search?c=tools lists them all.";
                    case GERMAN -> model + " kann keine Werkzeuge benutzen, ein Agent könnte also nicht damit arbeiten. Wähle ein Modell, das es kann: Oillamp - GUI schlägt einige vor, und ollama.com/search?c=tools listet alle auf.";
                    case SPANISH -> model + " no puede usar herramientas, así que un agente no podría trabajar con él. Elige un modelo que pueda: Oillamp - GUI sugiere algunos, y ollama.com/search?c=tools los muestra todos.";
                    case JAPANESE -> model + " はツールを使えないため、エージェントはこのモデルで作業できません。ツールを使えるモデルを選んでください。Oillamp - GUI がいくつか提案しており、ollama.com/search?c=tools にすべて載っています。";
                    case CHINESE -> model + " 无法使用工具，因此智能体无法用它工作。请选择能使用工具的模型：Oillamp - GUI 推荐了一些，ollama.com/search?c=tools 列出了全部。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> model + " cannot use tools, so a genie could not work with it. Choose a model that can: "
                    + "Genies suggests some, and ollama.com/search?c=tools lists them all.";
                case GERMAN -> model + " kann keine Werkzeuge benutzen, ein Dschinn könnte also nicht damit arbeiten. Wähle ein Modell, das es kann: Genies schlägt einige vor, und ollama.com/search?c=tools listet alle auf.";
                case SPANISH -> model + " no puede usar herramientas, así que un genio no podría trabajar con él. Elige un modelo que pueda: Genies sugiere algunos, y ollama.com/search?c=tools los muestra todos.";
                case JAPANESE -> model + " はツールを使えないため、ジーニーはこのモデルで作業できません。ツールを使えるモデルを選んでください。Genies がいくつか提案しており、ollama.com/search?c=tools にすべて載っています。";
                case CHINESE -> model + " 无法使用工具，因此精灵无法用它工作。请选择能使用工具的模型：Genies 推荐了一些，ollama.com/search?c=tools 列出了全部。";
            };
        }

        public String OLLAMA_COM_ANSWERED_FOR(int status, String archive) {
            return switch (lang.spoken()) {
                case ENGLISH -> "ollama.com answered " + status + " for " + archive + ".";
                case GERMAN -> "ollama.com antwortete auf " + archive + " mit " + status + ".";
                case SPANISH -> "ollama.com respondió " + status + " para " + archive + ".";
                case JAPANESE -> "ollama.com は " + archive + " に対して " + status + " を返しました。";
                case CHINESE -> "ollama.com 对 " + archive + " 返回了 " + status + "。";
            };
        }

        public String DOWNLOADING_OLLAMA_FAILED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Downloading Ollama failed: " + reason;
                case GERMAN -> "Das Herunterladen von Ollama ist fehlgeschlagen: " + reason;
                case SPANISH -> "La descarga de Ollama falló: " + reason;
                case JAPANESE -> "Ollama のダウンロードに失敗しました：" + reason;
                case CHINESE -> "下载 Ollama 失败：" + reason;
            };
        }

        public String DOWNLOADING_WHAT_OLLAMA_NEEDS_FOR_AMD_GRAPHICS_CARDS_FAILED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Downloading what Ollama needs for AMD graphics cards failed: " + reason;
                case GERMAN -> "Das Herunterladen dessen, was Ollama für AMD-Grafikkarten braucht, ist fehlgeschlagen: " + reason;
                case SPANISH -> "La descarga de lo que Ollama necesita para tarjetas gráficas AMD falló: " + reason;
                case JAPANESE -> "Ollama が AMD のグラフィックカードで使うもののダウンロードに失敗しました：" + reason;
                case CHINESE -> "下载 Ollama 支持 AMD 显卡所需的组件失败：" + reason;
            };
        }

        public String UNPACKING_OLLAMA_FAILED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Unpacking Ollama failed: " + reason;
                case GERMAN -> "Das Entpacken von Ollama ist fehlgeschlagen: " + reason;
                case SPANISH -> "No se pudo desempaquetar Ollama: " + reason;
                case JAPANESE -> "Ollama の展開に失敗しました：" + reason;
                case CHINESE -> "解压 Ollama 失败：" + reason;
            };
        }

        public String OLLAMA_ANSWERED(int status) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama answered " + status + ".";
                case GERMAN -> "Ollama antwortete mit " + status + ".";
                case SPANISH -> "Ollama respondió " + status + ".";
                case JAPANESE -> "Ollama は " + status + " を返しました。";
                case CHINESE -> "Ollama 返回了 " + status + "。";
            };
        }

        public String OLLAMA_COM_COULD_NOT_BE_REACHED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "ollama.com could not be reached. Check this computer's internet connection, then try again.";
                case GERMAN -> "ollama.com ist nicht erreichbar. Prüfe die Internetverbindung dieses Rechners und versuch es dann noch einmal.";
                case SPANISH -> "No se pudo conectar con ollama.com. Comprueba la conexión a internet de este equipo y vuelve a intentarlo.";
                case JAPANESE -> "ollama.com に接続できませんでした。このコンピューターのインターネット接続を確認して、もう一度お試しください。";
                case CHINESE -> "无法连接到 ollama.com。请检查这台电脑的网络连接，然后重试。";
            };
        }

        public String OLLAMA_DOES_NOT_ANSWER_ON_THIS_COMPUTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama does not answer on this computer.";
                case GERMAN -> "Ollama antwortet auf diesem Rechner nicht.";
                case SPANISH -> "Ollama no responde en este equipo.";
                case JAPANESE -> "このコンピューターの Ollama が応答しません。";
                case CHINESE -> "这台电脑上的 Ollama 没有响应。";
            };
        }

        public String LOOKING_AT_WHAT_IS_LEFT_TO_DO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Looking at what is left to do…";
                case GERMAN -> "Sehe nach, was noch zu tun ist…";
                case SPANISH -> "Mirando qué queda por hacer…";
                case JAPANESE -> "残りの作業を確認中…";
                case CHINESE -> "正在查看还剩哪些步骤…";
            };
        }

        public String DOWNLOADING_OLLAMA() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Downloading Ollama…";
                case GERMAN -> "Lade Ollama herunter…";
                case SPANISH -> "Descargando Ollama…";
                case JAPANESE -> "Ollama をダウンロード中…";
                case CHINESE -> "正在下载 Ollama…";
            };
        }

        public String DOWNLOADING_OLLAMA_SO_FAR(String amount) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Downloading Ollama: " + amount + ".";
                case GERMAN -> "Lade Ollama herunter: " + amount + ".";
                case SPANISH -> "Descargando Ollama: " + amount + ".";
                case JAPANESE -> "Ollama をダウンロード中：" + amount;
                case CHINESE -> "正在下载 Ollama：" + amount;
            };
        }

        public String DOWNLOADING_WHAT_OLLAMA_NEEDS_FOR_AMD_GRAPHICS_CARDS(String amount) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Downloading what Ollama needs for AMD graphics cards: " + amount + ".";
                case GERMAN -> "Lade herunter, was Ollama für AMD-Grafikkarten braucht: " + amount + ".";
                case SPANISH -> "Descargando lo que Ollama necesita para tarjetas gráficas AMD: " + amount + ".";
                case JAPANESE -> "Ollama が AMD のグラフィックカードで使うものをダウンロード中：" + amount;
                case CHINESE -> "正在下载 Ollama 支持 AMD 显卡所需的组件：" + amount;
            };
        }

        public String STARTING_OLLAMA() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Starting Ollama…";
                case GERMAN -> "Starte Ollama…";
                case SPANISH -> "Iniciando Ollama…";
                case JAPANESE -> "Ollama を起動中…";
                case CHINESE -> "正在启动 Ollama…";
            };
        }

        public String DOWNLOADING(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Downloading " + model + "…";
                case GERMAN -> "Lade " + model + " herunter…";
                case SPANISH -> "Descargando " + model + "…";
                case JAPANESE -> model + " をダウンロード中…";
                case CHINESE -> "正在下载 " + model + "…";
            };
        }

        public String DOWNLOADING_SO_FAR(String model, String amount) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Downloading " + model + ": " + amount + ".";
                case GERMAN -> "Lade " + model + " herunter: " + amount + ".";
                case SPANISH -> "Descargando " + model + ": " + amount + ".";
                case JAPANESE -> model + " をダウンロード中：" + amount;
                case CHINESE -> "正在下载 " + model + "：" + amount;
            };
        }

        public String WITH_TIME_LEFT(String amount, long minutes) {
            return switch (lang.spoken()) {
                case ENGLISH -> amount + (minutes < 1 ? ", less than a minute left" : minutes == 1 ? ", about a minute left" : ", about " + minutes + " minutes left");
                case GERMAN -> amount + (minutes < 1 ? ", noch weniger als eine Minute" : minutes == 1 ? ", noch etwa eine Minute" : ", noch etwa " + minutes + " Minuten");
                case SPANISH -> amount + (minutes < 1 ? ", queda menos de un minuto" : minutes == 1 ? ", queda un minuto aproximadamente" : ", quedan unos " + minutes + " minutos");
                case JAPANESE -> amount + (minutes < 1 ? "、残り 1 分未満" : "、残り約 " + minutes + " 分");
                case CHINESE -> amount + (minutes < 1 ? "，剩余不到 1 分钟" : "，剩余约 " + minutes + " 分钟");
            };
        }

        public String AMOUNT_OF(String done, String total) {
            return switch (lang.spoken()) {
                case ENGLISH -> done + " of " + total;
                case GERMAN -> done + " von " + total;
                case SPANISH -> done + " de " + total;
                case JAPANESE -> done + " / " + total;
                case CHINESE -> done + " / " + total;
            };
        }

        public String PREPARING_FOR_GENIES(String model) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Preparing " + model + " for sandboxes…";
                    case GERMAN -> "Bereite " + model + " für Sandboxes vor…";
                    case SPANISH -> "Preparando " + model + " para los sandboxes…";
                    case JAPANESE -> model + " をサンドボックス用に準備中…";
                    case CHINESE -> "正在为沙箱准备 " + model + "…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Preparing " + model + " for genies…";
                case GERMAN -> "Bereite " + model + " für Dschinns vor…";
                case SPANISH -> "Preparando " + model + " para los genios…";
                case JAPANESE -> model + " をジーニー用に準備中…";
                case CHINESE -> "正在为精灵准备 " + model + "…";
            };
        }

        public String TRYING_ITS_FIRST_ANSWER_LOADS_IT_WHICH_CAN_TAKE_A_FEW_MINUTES(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Trying " + model + ". Its first answer loads it, which can take a few minutes…";
                case GERMAN -> "Probiere " + model + " aus. Die erste Antwort lädt das Modell, das kann ein paar Minuten dauern…";
                case SPANISH -> "Probando " + model + ". Su primera respuesta lo carga, lo que puede tardar unos minutos…";
                case JAPANESE -> model + " を試しています。最初の応答でモデルを読み込むため、数分かかることがあります…";
                case CHINESE -> "正在试用 " + model + "。第一次回答时会加载它，可能需要几分钟…";
            };
        }

        public String STOPPED_WHAT_WAS_DOWNLOADED_OF_A_MODEL_IS_KEPT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stopped. What was downloaded of a model is kept, and getting it again goes on from there.";
                case GERMAN -> "Angehalten. Was von einem Modell schon heruntergeladen ist, bleibt erhalten, und beim nächsten Mal geht es dort weiter.";
                case SPANISH -> "Detenido. Lo que se descargó de un modelo se conserva, y al volver a pedirlo se sigue desde ahí.";
                case JAPANESE -> "停止しました。モデルのダウンロード済みの部分は残り、次はそこから続きます。";
                case CHINESE -> "已停止。模型已下载的部分会保留，再次获取时会从那里继续。";
            };
        }

        public String YOUR_GENIES_MODEL() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Model for your sandboxes";
                    case GERMAN -> "Modell deiner Sandboxes";
                    case SPANISH -> "Modelo de tus sandboxes";
                    case JAPANESE -> "サンドボックスのモデル";
                    case CHINESE -> "沙箱使用的模型";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Your genies' model";
                case GERMAN -> "Das Modell deiner Dschinns";
                case SPANISH -> "El modelo de tus genios";
                case JAPANESE -> "ジーニーのモデル";
                case CHINESE -> "精灵使用的模型";
            };
        }

        public String SETTINGS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Settings";
                case GERMAN -> "Einstellungen";
                case SPANISH -> "Ajustes";
                case JAPANESE -> "設定";
                case CHINESE -> "设置";
            };
        }

        public String WHERE_YOUR_GENIES_MODEL_RUNS_AND_HOW_THEY_REACH_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Where your sandboxes' model runs, and how they reach it.";
                    case GERMAN -> "Wo das Modell deiner Sandboxes läuft und wie sie es erreichen.";
                    case SPANISH -> "Dónde funciona el modelo de tus sandboxes y cómo llegan a él.";
                    case JAPANESE -> "サンドボックスのモデルがどこで動き、どうやって接続するか。";
                    case CHINESE -> "沙箱的模型在哪里运行，以及它们如何连接到模型。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Where your genies' model runs, and how they reach it.";
                case GERMAN -> "Wo das Modell deiner Dschinns läuft und wie sie es erreichen.";
                case SPANISH -> "Dónde funciona el modelo de tus genios y cómo llegan a él.";
                case JAPANESE -> "ジーニーのモデルがどこで動き、どうやって接続するか。";
                case CHINESE -> "精灵的模型在哪里运行，以及它们如何连接到模型。";
            };
        }

        public String GENIES_SETS_UP_A_MODEL_ON_THIS_COMPUTER_FOR_YOU_WITH_OLLAMA() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI sets up a model on this computer for you, with Ollama: free, and your conversations stay here.";
                    case GERMAN -> "Oillamp - GUI richtet dir mit Ollama ein Modell auf diesem Rechner ein: kostenlos, und deine Gespräche bleiben hier.";
                    case SPANISH -> "Oillamp - GUI te instala un modelo en este equipo con Ollama: es gratis y tus conversaciones no salen de aquí.";
                    case JAPANESE -> "Oillamp - GUI が Ollama を使って、このコンピューターにモデルを用意します。無料で、会話が外に出ることもありません。";
                    case CHINESE -> "Oillamp - GUI 会用 Ollama 在这台电脑上为你配置模型：免费，而且你的对话不会离开这台电脑。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies sets up a model on this computer for you, with Ollama: free, and your conversations stay here.";
                case GERMAN -> "Genies richtet dir mit Ollama ein Modell auf diesem Rechner ein: kostenlos, und deine Gespräche bleiben hier.";
                case SPANISH -> "Genies te instala un modelo en este equipo con Ollama: es gratis y tus conversaciones no salen de aquí.";
                case JAPANESE -> "Genies が Ollama を使って、このコンピューターにモデルを用意します。無料で、会話が外に出ることもありません。";
                case CHINESE -> "Genies 会用 Ollama 在这台电脑上为你配置模型：免费，而且你的对话不会离开这台电脑。";
            };
        }

        public String ADVANCED_EDEN_AI_OR_A_MODEL_SERVER_OF_YOUR_OWN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Advanced: Eden AI, or a model server of your own";
                case GERMAN -> "Erweitert: Eden AI oder ein eigener Modellserver";
                case SPANISH -> "Avanzado: Eden AI o un servidor de modelos propio";
                case JAPANESE -> "詳細設定：Eden AI または独自のモデルサーバー";
                case CHINESE -> "高级：Eden AI 或你自己的模型服务器";
            };
        }

        public String FOR_A_MODEL_ELSEWHERE_OR_A_MODEL_SERVER_OTHER_THAN_OLLAMA() {
            return switch (lang.spoken()) {
                case ENGLISH -> "For a model elsewhere, or a model server on this computer other than Ollama";
                case GERMAN -> "Für ein Modell anderswo, oder einen anderen Modellserver als Ollama auf diesem Rechner";
                case SPANISH -> "Para un modelo en otro sitio, o un servidor de modelos en este equipo que no sea Ollama";
                case JAPANESE -> "ほかの場所のモデルや、このコンピューター上の Ollama 以外のモデルサーバーを使う場合";
                case CHINESE -> "适用于其他位置的模型，或这台电脑上 Ollama 以外的模型服务器";
            };
        }

        public String BACK_TO_THE_SIMPLE_WAY_OLLAMA_SET_UP_BY_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Back to the simple way: Ollama, set up by Oillamp - GUI";
                    case GERMAN -> "Zurück zum einfachen Weg: Ollama, eingerichtet von Oillamp - GUI";
                    case SPANISH -> "Volver a lo sencillo: Ollama, instalado por Oillamp - GUI";
                    case JAPANESE -> "かんたん設定に戻る：Oillamp - GUI が用意する Ollama";
                    case CHINESE -> "回到简单方式：由 Oillamp - GUI 配置的 Ollama";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Back to the simple way: Ollama, set up by Genies";
                case GERMAN -> "Zurück zum einfachen Weg: Ollama, eingerichtet von Genies";
                case SPANISH -> "Volver a lo sencillo: Ollama, instalado por Genies";
                case JAPANESE -> "かんたん設定に戻る：Genies が用意する Ollama";
                case CHINESE -> "回到简单方式：由 Genies 配置的 Ollama";
            };
        }

        public String THIS_COMPUTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "This computer";
                case GERMAN -> "Dieser Rechner";
                case SPANISH -> "Este equipo";
                case JAPANESE -> "このコンピューター";
                case CHINESE -> "这台电脑";
            };
        }

        public String GENIES_IS_LOOKING_WHAT_THIS_COMPUTER_HAS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI is checking what this computer has…";
                    case GERMAN -> "Oillamp - GUI schaut, was dieser Rechner hat…";
                    case SPANISH -> "Oillamp - GUI está mirando qué tiene este equipo…";
                    case JAPANESE -> "Oillamp - GUI がこのコンピューターの性能を調べています…";
                    case CHINESE -> "Oillamp - GUI 正在查看这台电脑的配置…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies is looking what this computer has…";
                case GERMAN -> "Genies schaut, was dieser Rechner hat…";
                case SPANISH -> "Genies está mirando qué tiene este equipo…";
                case JAPANESE -> "Genies がこのコンピューターの性能を調べています…";
                case CHINESE -> "Genies 正在查看这台电脑的配置…";
            };
        }

        public String OLLAMA() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama";
                case GERMAN -> "Ollama";
                case SPANISH -> "Ollama";
                case JAPANESE -> "Ollama";
                case CHINESE -> "Ollama";
            };
        }

        public String MODEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Model";
                case GERMAN -> "Modell";
                case SPANISH -> "Modelo";
                case JAPANESE -> "モデル";
                case CHINESE -> "模型";
            };
        }

        public String GENIES_SUGGESTS_THE_BEST_MODEL_THIS_COMPUTER_RUNS_WELL() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH ->
                        "Oillamp - GUI suggests the best model this computer runs well. Any other "
                        + "Ollama model that can use tools works too: ollama.com/search?c=tools lists them.";
                    case GERMAN -> "Oillamp - GUI schlägt das beste Modell vor, das auf diesem Rechner gut läuft. Jedes andere Ollama-Modell, das Werkzeuge nutzen kann, geht auch: ollama.com/search?c=tools listet sie auf.";
                    case SPANISH -> "Oillamp - GUI te sugiere el mejor modelo que funciona bien en este equipo. También sirve cualquier otro modelo de Ollama que sepa usar herramientas: ollama.com/search?c=tools los muestra.";
                    case JAPANESE -> "Oillamp - GUI は、このコンピューターで快適に動く最適なモデルを提案します。ツールを使える Ollama のモデルなら、ほかのものでも使えます。一覧は ollama.com/search?c=tools にあります。";
                    case CHINESE -> "Oillamp - GUI 会推荐这台电脑能流畅运行的最佳模型。其他支持工具调用的 Ollama 模型也可以使用，列表见 ollama.com/search?c=tools。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Genies suggests the best model this computer runs well. Any other "
                    + "Ollama model that can use tools works too: ollama.com/search?c=tools lists them.";
                case GERMAN -> "Genies schlägt das beste Modell vor, das auf diesem Rechner gut läuft. Jedes andere Ollama-Modell, das Werkzeuge nutzen kann, geht auch: ollama.com/search?c=tools listet sie auf.";
                case SPANISH -> "Genies te sugiere el mejor modelo que funciona bien en este equipo. También sirve cualquier otro modelo de Ollama que sepa usar herramientas: ollama.com/search?c=tools los muestra.";
                case JAPANESE -> "Genies は、このコンピューターで快適に動く最適なモデルを提案します。ツールを使える Ollama のモデルなら、ほかのものでも使えます。一覧は ollama.com/search?c=tools にあります。";
                case CHINESE -> "Genies 会推荐这台电脑能流畅运行的最佳模型。其他支持工具调用的 Ollama 模型也可以使用，列表见 ollama.com/search?c=tools。";
            };
        }

        public String YOUR_GENIES_USE(String wanted) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Your sandboxes use " + wanted + ".";
                    case GERMAN -> "Deine Sandboxes nutzen " + wanted + ".";
                    case SPANISH -> "Tus sandboxes usan " + wanted + ".";
                    case JAPANESE -> "サンドボックスは " + wanted + " を使っています。";
                    case CHINESE -> "你的沙箱正在使用 " + wanted + "。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Your genies use " + wanted + ".";
                case GERMAN -> "Deine Dschinns nutzen " + wanted + ".";
                case SPANISH -> "Tus genios usan " + wanted + ".";
                case JAPANESE -> "ジーニーは " + wanted + " を使っています。";
                case CHINESE -> "你的精灵正在使用 " + wanted + "。";
            };
        }

        public String STOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stop";
                case GERMAN -> "Anhalten";
                case SPANISH -> "Detener";
                case JAPANESE -> "停止";
                case CHINESE -> "停止";
            };
        }

        public String STOP_SETTING_UP_A_MODELS_DOWNLOAD_GOES_ON_THE_NEXT_TIME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stop setting up. A model's download goes on from where it was the next time";
                case GERMAN -> "Einrichtung anhalten. Der Download eines Modells geht beim nächsten Mal dort weiter, wo er war";
                case SPANISH -> "Detener la instalación. La descarga de un modelo seguirá donde se quedó la próxima vez";
                case JAPANESE -> "セットアップを止めます。モデルのダウンロードは、次回中断したところから再開します";
                case CHINESE -> "停止配置。模型下载下次会从中断处继续";
            };
        }

        public String UNTIL_THEN_YOUR_GENIES_USE(String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Until then, your " + (lang.tone() == Tone.TECHNICAL ? "sandboxes" : "genies") + " use " + model + ".";
                case GERMAN -> "Bis dahin nutzen deine " + (lang.tone() == Tone.TECHNICAL ? "Sandboxes" : "Dschinns") + " " + model + ".";
                case SPANISH -> "Hasta entonces, tus " + (lang.tone() == Tone.TECHNICAL ? "sandboxes" : "genios") + " usan " + model + ".";
                case JAPANESE -> "それまでは、" + (lang.tone() == Tone.TECHNICAL ? "サンドボックス" : "ジーニー") + "は " + model + " を使います。";
                case CHINESE -> "在此之前，你的" + (lang.tone() == Tone.TECHNICAL ? "沙箱" : "精灵") + "会使用 " + model + "。";
            };
        }

        public String UNTIL_THEN_YOUR_GENIES_USE_EDEN_AI() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Until then, your sandboxes use Eden AI.";
                    case GERMAN -> "Bis dahin nutzen deine Sandboxes Eden AI.";
                    case SPANISH -> "Hasta entonces, tus sandboxes usan Eden AI.";
                    case JAPANESE -> "それまでは、サンドボックスは Eden AI を使います。";
                    case CHINESE -> "在此之前，你的沙箱会使用 Eden AI。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Until then, your genies use Eden AI.";
                case GERMAN -> "Bis dahin nutzen deine Dschinns Eden AI.";
                case SPANISH -> "Hasta entonces, tus genios usan Eden AI.";
                case JAPANESE -> "それまでは、ジーニーは Eden AI を使います。";
                case CHINESE -> "在此之前，你的精灵会使用 Eden AI。";
            };
        }

        public String UNTIL_THEN_YOUR_GENIES_USE_THE_MODEL_SERVER_AT(String at) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Until then, your sandboxes use the model server at " + at + ".";
                    case GERMAN -> "Bis dahin nutzen deine Sandboxes den Modellserver unter " + at + ".";
                    case SPANISH -> "Hasta entonces, tus sandboxes usan el servidor de modelos de " + at + ".";
                    case JAPANESE -> "それまでは、サンドボックスは " + at + " のモデルサーバーを使います。";
                    case CHINESE -> "在此之前，你的沙箱会使用位于 " + at + " 的模型服务器。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Until then, your genies use the model server at " + at + ".";
                case GERMAN -> "Bis dahin nutzen deine Dschinns den Modellserver unter " + at + ".";
                case SPANISH -> "Hasta entonces, tus genios usan el servidor de modelos de " + at + ".";
                case JAPANESE -> "それまでは、ジーニーは " + at + " のモデルサーバーを使います。";
                case CHINESE -> "在此之前，你的精灵会使用位于 " + at + " 的模型服务器。";
            };
        }

        public String THE_MODEL_RUNS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The model runs";
                case GERMAN -> "Das Modell läuft";
                case SPANISH -> "El modelo funciona";
                case JAPANESE -> "モデルの実行場所";
                case CHINESE -> "模型运行于";
            };
        }

        public String AT_EDEN_AI() {
            return switch (lang.spoken()) {
                case ENGLISH -> "at Eden AI";
                case GERMAN -> "bei Eden AI";
                case SPANISH -> "en Eden AI";
                case JAPANESE -> "Eden AI";
                case CHINESE -> "Eden AI";
            };
        }

        public String IN_THE_EU_WITH_YOUR_EDEN_AI_KEY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "In the EU, with your Eden AI key.";
                case GERMAN -> "In der EU, mit deinem Eden-AI-Schlüssel.";
                case SPANISH -> "En la UE, con tu clave de Eden AI.";
                case JAPANESE -> "EU 内で、あなたの Eden AI キーを使います。";
                case CHINESE -> "在欧盟境内，使用你的 Eden AI 密钥。";
            };
        }

        public String ON_A_SERVER_ELSEWHERE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "on a server elsewhere";
                case GERMAN -> "auf einem Server anderswo";
                case SPANISH -> "en un servidor de otro sitio";
                case JAPANESE -> "ほかの場所のサーバー";
                case CHINESE -> "其他位置的服务器";
            };
        }

        public String A_MODEL_SERVER_OF_YOUR_OWN_ON_ANOTHER_MACHINE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A model server of your own on another machine, such as Ollama behind a proxy that asks for a key.";
                case GERMAN -> "Ein eigener Modellserver auf einem anderen Rechner, etwa Ollama hinter einem Proxy, der einen Schlüssel verlangt.";
                case SPANISH -> "Un servidor de modelos propio en otra máquina, como Ollama detrás de un proxy que pide una clave.";
                case JAPANESE -> "別のマシンにある独自のモデルサーバー。たとえば、キーを求めるプロキシの背後にある Ollama など。";
                case CHINESE -> "你自己在另一台机器上的模型服务器，例如部署在需要密钥的代理之后的 Ollama。";
            };
        }

        public String ON_THIS_COMPUTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "on this computer";
                case GERMAN -> "auf diesem Rechner";
                case SPANISH -> "en este equipo";
                case JAPANESE -> "このコンピューター";
                case CHINESE -> "这台电脑";
            };
        }

        public String A_MODEL_SERVER_SUCH_AS_OLLAMA_LM_STUDIO_OR_LLAMA_CPP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A model server such as Ollama, LM Studio or llama.cpp.";
                case GERMAN -> "Ein Modellserver wie Ollama, LM Studio oder llama.cpp.";
                case SPANISH -> "Un servidor de modelos como Ollama, LM Studio o llama.cpp.";
                case JAPANESE -> "Ollama、LM Studio、llama.cpp などのモデルサーバー。";
                case CHINESE -> "Ollama、LM Studio 或 llama.cpp 等模型服务器。";
            };
        }

        public String KEY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Key";
                case GERMAN -> "Schlüssel";
                case SPANISH -> "Clave";
                case JAPANESE -> "キー";
                case CHINESE -> "密钥";
            };
        }

        public String USE(String variable) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Use " + variable;
                case GERMAN -> variable + " verwenden";
                case SPANISH -> "Usar " + variable;
                case JAPANESE -> variable + " を使う";
                case CHINESE -> "使用 " + variable;
            };
        }

        public String FOUND_WHERE_GENIES_WAS_STARTED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Found where Oillamp - GUI was started.";
                    case GERMAN -> "Dort gefunden, wo Oillamp - GUI gestartet wurde.";
                    case SPANISH -> "Encontrada donde se inició Oillamp - GUI.";
                    case JAPANESE -> "Oillamp - GUI を起動した環境で見つかりました。";
                    case CHINESE -> "已在启动 Oillamp - GUI 的环境中找到。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Found where Genies was started.";
                case GERMAN -> "Dort gefunden, wo Genies gestartet wurde.";
                case SPANISH -> "Encontrada donde se inició Genies.";
                case JAPANESE -> "Genies を起動した環境で見つかりました。";
                case CHINESE -> "已在启动 Genies 的环境中找到。";
            };
        }

        public String NOT_SET_WHERE_GENIES_WAS_STARTED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Not set where Oillamp - GUI was started.";
                    case GERMAN -> "Dort nicht gesetzt, wo Oillamp - GUI gestartet wurde.";
                    case SPANISH -> "No está definida donde se inició Oillamp - GUI.";
                    case JAPANESE -> "Oillamp - GUI を起動した環境では設定されていません。";
                    case CHINESE -> "启动 Oillamp - GUI 的环境中未设置。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Not set where Genies was started.";
                case GERMAN -> "Dort nicht gesetzt, wo Genies gestartet wurde.";
                case SPANISH -> "No está definida donde se inició Genies.";
                case JAPANESE -> "Genies を起動した環境では設定されていません。";
                case CHINESE -> "启动 Genies 的环境中未设置。";
            };
        }

        public String USE_THIS_KEY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Use this key:";
                case GERMAN -> "Diesen Schlüssel verwenden:";
                case SPANISH -> "Usar esta clave:";
                case JAPANESE -> "このキーを使う：";
                case CHINESE -> "使用此密钥：";
            };
        }

        public String THE_KEY_STAYS_ON_THIS_COMPUTER_GENIES_NEVER_SEE_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The key stays on this computer. The sandboxes never see it: oillamp adds it to their requests only when they leave the sandbox. An entered key is stored in a file only you can read.";
                    case GERMAN -> "Der Schlüssel bleibt auf diesem Rechner. Die Sandboxes sehen ihn nie: oillamp fügt ihn ihren Anfragen erst hinzu, wenn sie die Sandbox verlassen. Ein eingegebener Schlüssel liegt in einer Datei, die nur du lesen kannst.";
                    case SPANISH -> "La clave se queda en este equipo. Los sandboxes nunca la ven: oillamp la añade a sus peticiones cuando salen del sandbox. Una clave introducida se guarda en un archivo que solo tú puedes leer.";
                    case JAPANESE -> "キーはこのコンピューターから出ません。サンドボックスがキーを見ることはなく、リクエストがサンドボックスを出るときに oillamp が付け加えます。入力したキーは、あなただけが読めるファイルに保存されます。";
                    case CHINESE -> "密钥只保存在这台电脑上。沙箱永远看不到它：请求离开沙箱时，才由 oillamp 加上密钥。你输入的密钥会保存在只有你能读取的文件中。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "The key stays on this computer. Genies never see it: oillamp adds it to "
                    + "their requests as they leave the sandbox. An entered key is kept in a file only you can read.";
                case GERMAN -> "Der Schlüssel bleibt auf diesem Rechner. Die Dschinns sehen ihn nie: oillamp fügt ihn ihren Anfragen erst hinzu, wenn sie die Sandbox verlassen. Ein eingegebener Schlüssel liegt in einer Datei, die nur du lesen kannst.";
                case SPANISH -> "La clave se queda en este equipo. Los genios nunca la ven: oillamp la añade a sus peticiones cuando salen del sandbox. Una clave introducida se guarda en un archivo que solo tú puedes leer.";
                case JAPANESE -> "キーはこのコンピューターから出ません。ジーニーがキーを見ることはなく、リクエストがサンドボックスを出るときに oillamp が付け加えます。入力したキーは、あなただけが読めるファイルに保存されます。";
                case CHINESE -> "密钥只保存在这台电脑上。精灵永远看不到它：请求离开沙箱时，才由 oillamp 加上密钥。你输入的密钥会保存在只有你能读取的文件中。";
            };
        }

        public String ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Address";
                case GERMAN -> "Adresse";
                case SPANISH -> "Dirección";
                case JAPANESE -> "アドレス";
                case CHINESE -> "地址";
            };
        }

        public String WHERE_THE_SERVERS_API_IS_IT_MUST_BE_HTTPS() {
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Where the server's OpenAI-style API is, such as "
                    + "https://ollama.example.com/v1. It must be https://, because the key goes with every request.";
                case GERMAN -> "Wo die OpenAI-artige API des Servers liegt, etwa https://ollama.example.com/v1. Sie muss mit https:// beginnen, weil der Schlüssel bei jeder Anfrage mitgeht.";
                case SPANISH -> "Dónde está la API al estilo de OpenAI del servidor, como https://ollama.example.com/v1. Debe ser https://, porque la clave viaja con cada petición.";
                case JAPANESE -> "サーバーの OpenAI 互換 API の場所。例：https://ollama.example.com/v1。キーがリクエストのたびに送られるため、https:// でなければなりません。";
                case CHINESE -> "服务器的 OpenAI 兼容 API 地址，例如 https://ollama.example.com/v1。由于每次请求都会附带密钥，必须使用 https://。";
            };
        }

        public String LEAVE_IT_EMPTY_IF_THE_SERVER_ASKS_FOR_NONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Leave it empty if the server asks for none.";
                case GERMAN -> "Leer lassen, wenn der Server keinen verlangt.";
                case SPANISH -> "Déjala vacía si el servidor no pide ninguna.";
                case JAPANESE -> "サーバーがキーを求めない場合は空欄のままにしてください。";
                case CHINESE -> "如果服务器不需要密钥，请留空。";
            };
        }

        public String WHERE_THE_SERVERS_API_IS_ON_THIS_COMPUTER_NO_KEY_IS_NEEDED() {
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Where the server's OpenAI-style API is: http://127.0.0.1:11434/v1 for Ollama, "
                    + "http://127.0.0.1:1234/v1 for LM Studio, http://127.0.0.1:8080/v1 for llama.cpp. No key is needed.";
                case GERMAN -> "Wo die OpenAI-artige API des Servers liegt: http://127.0.0.1:11434/v1 für Ollama, http://127.0.0.1:1234/v1 für LM Studio, http://127.0.0.1:8080/v1 für llama.cpp. Ein Schlüssel ist nicht nötig.";
                case SPANISH -> "Dónde está la API al estilo de OpenAI del servidor: http://127.0.0.1:11434/v1 para Ollama, http://127.0.0.1:1234/v1 para LM Studio, http://127.0.0.1:8080/v1 para llama.cpp. No hace falta clave.";
                case JAPANESE -> "サーバーの OpenAI 互換 API の場所。Ollama なら http://127.0.0.1:11434/v1、LM Studio なら http://127.0.0.1:1234/v1、llama.cpp なら http://127.0.0.1:8080/v1 です。キーは不要です。";
                case CHINESE -> "服务器的 OpenAI 兼容 API 地址：Ollama 为 http://127.0.0.1:11434/v1，LM Studio 为 http://127.0.0.1:1234/v1，llama.cpp 为 http://127.0.0.1:8080/v1。无需密钥。";
            };
        }

        public String LOOK_UP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Look up";
                case GERMAN -> "Nachsehen";
                case SPANISH -> "Consultar";
                case JAPANESE -> "一覧を取得";
                case CHINESE -> "查询";
            };
        }

        public String ASK_THE_SERVICE_WHICH_MODELS_IT_OFFERS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ask the service which models it offers";
                case GERMAN -> "Den Dienst fragen, welche Modelle er anbietet";
                case SPANISH -> "Preguntar al servicio qué modelos ofrece";
                case JAPANESE -> "提供されているモデルをサービスに問い合わせます";
                case CHINESE -> "向服务查询它提供哪些模型";
            };
        }

        public String YOUR_GENIES_CAN_REACH_THEIR_MODEL() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Your sandboxes can reach their model.";
                    case GERMAN -> "Deine Sandboxes erreichen ihr Modell.";
                    case SPANISH -> "Tus sandboxes pueden llegar a su modelo.";
                    case JAPANESE -> "サンドボックスはモデルに接続できます。";
                    case CHINESE -> "你的沙箱可以连接到它们的模型。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Your genies can reach their model.";
                case GERMAN -> "Deine Dschinns erreichen ihr Modell.";
                case SPANISH -> "Tus genios pueden llegar a su modelo.";
                case JAPANESE -> "ジーニーはモデルに接続できます。";
                case CHINESE -> "你的精灵可以连接到它们的模型。";
            };
        }

        public String DONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Done";
                case GERMAN -> "Fertig";
                case SPANISH -> "Listo";
                case JAPANESE -> "完了";
                case CHINESE -> "完成";
            };
        }

        public String YOUR_FIRST_GENIE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Your first sandbox";
                    case GERMAN -> "Deine erste Sandbox";
                    case SPANISH -> "Tu primer sandbox";
                    case JAPANESE -> "最初のサンドボックス";
                    case CHINESE -> "你的第一个沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Your first genie";
                case GERMAN -> "Dein erster Dschinn";
                case SPANISH -> "Tu primer genio";
                case JAPANESE -> "最初のジーニー";
                case CHINESE -> "你的第一个精灵";
            };
        }

        public String A_GENIE_WITH_A_SANDBOXED_DESKTOP_OF_ITS_OWN_THAT_WAKES_AT_ONCE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "A sandbox with its own Linux desktop that starts at once";
                    case GERMAN -> "Eine Sandbox mit eigenem Linux-Desktop, die sofort startet";
                    case SPANISH -> "Un sandbox con su propio escritorio Linux, que se inicia enseguida";
                    case JAPANESE -> "専用の Linux デスクトップを持ち、すぐに起動するサンドボックス";
                    case CHINESE -> "拥有自己 Linux 桌面、创建后立即启动的沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "A genie, with a sandboxed desktop of its own, that wakes at once";
                case GERMAN -> "Ein Dschinn mit eigenem Desktop in einer Sandbox, der sofort aufwacht";
                case SPANISH -> "Un genio con su propio escritorio aislado, que despierta enseguida";
                case JAPANESE -> "サンドボックス内に専用のデスクトップを持ち、すぐに起きるジーニー";
                case CHINESE -> "拥有自己沙箱桌面的精灵，创建后立即唤醒";
            };
        }

        public String PERSONALIZATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Personalization";
                case GERMAN -> "Personalisierung";
                case SPANISH -> "Personalización";
                case JAPANESE -> "パーソナライズ";
                case CHINESE -> "个性化";
            };
        }

        public String ITS_LIGHT_ITS_LANGUAGE_AND_ITS_TONE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Theme, language and tone.";
                    case GERMAN -> "Design, Sprache und Ton.";
                    case SPANISH -> "Tema, idioma y tono.";
                    case JAPANESE -> "テーマ、言語、トーン。";
                    case CHINESE -> "主题、语言与语气。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Its light, its language, and its voice.";
                case GERMAN -> "Licht, Sprache und Stimme der Lampe.";
                case SPANISH -> "Luz, idioma y voz de la lámpara.";
                case JAPANESE -> "ランプの明かり、言葉、声。";
                case CHINESE -> "神灯的光、语言与声音。";
            };
        }

        public String THE_LANGUAGE_GENIES_SPEAKS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The language Oillamp - GUI speaks";
                    case GERMAN -> "Die Sprache, in der Oillamp - GUI mit dir spricht";
                    case SPANISH -> "El idioma en el que te habla Oillamp - GUI";
                    case JAPANESE -> "Oillamp - GUI の表示言語";
                    case CHINESE -> "Oillamp - GUI 的界面语言";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "The language Genies speaks";
                case GERMAN -> "Die Sprache, in der Genies mit dir spricht";
                case SPANISH -> "El idioma en el que te habla Genies";
                case JAPANESE -> "Genies の表示言語";
                case CHINESE -> "Genies 的界面语言";
            };
        }

        public String THE_TONE_GENIES_SPEAKS_IN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "How Oillamp - GUI speaks to you: playfully, or technically";
                    case GERMAN -> "Wie Oillamp - GUI mit dir spricht: verspielt oder technisch";
                    case SPANISH -> "Cómo te habla Oillamp - GUI: con juego o con precisión técnica";
                    case JAPANESE -> "Oillamp - GUI の話し方：親しみやすく、または技術的に";
                    case CHINESE -> "Oillamp - GUI 与你交谈的方式：轻松或技术";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "How Genies speaks to you: playfully, or technically";
                case GERMAN -> "Wie Genies mit dir spricht: verspielt oder technisch";
                case SPANISH -> "Cómo te habla Genies: con juego o con precisión técnica";
                case JAPANESE -> "Genies の話し方：親しみやすく、または技術的に";
                case CHINESE -> "Genies 与你交谈的方式：轻松或技术";
            };
        }

        public String PLAYFUL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Playful";
                case GERMAN -> "Verspielt";
                case SPANISH -> "Juguetón";
                case JAPANESE -> "親しみやすい";
                case CHINESE -> "轻松";
            };
        }

        public String TECHNICAL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Technical";
                case GERMAN -> "Technisch";
                case SPANISH -> "Técnico";
                case JAPANESE -> "技術的";
                case CHINESE -> "技术";
            };
        }

        public String DARK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Dark";
                case GERMAN -> "Dunkel";
                case SPANISH -> "Oscuro";
                case JAPANESE -> "ダーク";
                case CHINESE -> "深色";
            };
        }

        public String LIGHT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Light";
                case GERMAN -> "Hell";
                case SPANISH -> "Claro";
                case JAPANESE -> "ライト";
                case CHINESE -> "浅色";
            };
        }

        public String WELCOME_TO_GENIES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Welcome to Oillamp - GUI";
                    case GERMAN -> "Willkommen bei Oillamp - GUI";
                    case SPANISH -> "Te damos la bienvenida a Oillamp - GUI";
                    case JAPANESE -> "Oillamp - GUI へようこそ";
                    case CHINESE -> "欢迎使用 Oillamp - GUI";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Welcome to Genies";
                case GERMAN -> "Willkommen bei Genies";
                case SPANISH -> "Te damos la bienvenida a Genies";
                case JAPANESE -> "Genies へようこそ";
                case CHINESE -> "欢迎使用 Genies";
            };
        }

        public String A_GENIE_IS_AN_AI_HELPER_WITH_A_COMPUTER_OF_ITS_OWN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI is a graphical interface for creating and configuring sandboxes, with an out-of-the-box agent setup.";
                    case GERMAN -> "Oillamp - GUI ist eine grafische Oberfläche zum Erstellen und Konfigurieren von Sandboxes, mit einer vorkonfigurierten Agent-Einrichtung.";
                    case SPANISH -> "Oillamp - GUI es una interfaz gráfica para crear y configurar sandboxes, con un agente ya preparado para funcionar.";
                    case JAPANESE -> "Oillamp - GUI は、サンドボックスを作成して設定するためのグラフィカルなインターフェースで、エージェントをすぐに使える状態で用意します。";
                    case CHINESE -> "Oillamp - GUI 是一个用于创建和配置沙箱的图形界面，并内置开箱即用的智能体配置。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "A genie is an AI helper with a computer of its own: a Linux desktop in a sandbox, "
                    + "where it can browse the web, run programs and make files, without ever touching yours.";
                case GERMAN -> "Ein Dschinn ist ein KI-Helfer mit einem eigenen Computer: einem Linux-Desktop in einer Sandbox, wo er im Web surfen, Programme ausführen und Dateien anlegen kann, ohne je deinen anzurühren.";
                case SPANISH -> "Un genio es un asistente de IA con su propio ordenador: un escritorio Linux dentro de un sandbox, donde puede navegar por la web, ejecutar programas y crear archivos sin tocar nunca el tuyo.";
                case JAPANESE -> "ジーニーは、自分専用のコンピューターを持つ AI アシスタントです。サンドボックス内の Linux デスクトップで、Web を見たり、プログラムを動かしたり、ファイルを作ったりしますが、あなたのコンピューターには一切触れません。";
                case CHINESE -> "精灵是拥有自己电脑的 AI 助手：它在沙箱中的 Linux 桌面上浏览网页、运行程序、创建文件，绝不会碰你的电脑。";
            };
        }

        public String GENIES_FOUND_AN_EDEN_AI_KEY_WHERE_IT_WAS_STARTED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI found an Eden AI key where it was started, so your sandboxes can use Eden AI right away. Or have Oillamp - GUI set up a model on this computer instead: the simple way, below.";
                    case GERMAN -> "Oillamp - GUI hat dort, wo es gestartet wurde, einen Eden-AI-Schlüssel gefunden, deine Sandboxes können also sofort Eden AI nutzen. Oder lass Oillamp - GUI stattdessen ein Modell auf diesem Rechner einrichten: der einfache Weg, unten.";
                    case SPANISH -> "Oillamp - GUI encontró una clave de Eden AI donde se inició, así que tus sandboxes pueden usar Eden AI desde ya. O deja que Oillamp - GUI instale un modelo en este equipo: la forma sencilla, más abajo.";
                    case JAPANESE -> "Oillamp - GUI を起動した環境で Eden AI のキーが見つかったので、サンドボックスはすぐに Eden AI を使えます。代わりに、このコンピューターにモデルを用意することもできます。下のかんたん設定をご覧ください。";
                    case CHINESE -> "Oillamp - GUI 在启动环境中找到了 Eden AI 密钥，所以你的沙箱现在就能使用 Eden AI。也可以让 Oillamp - GUI 在这台电脑上配置模型：见下方的简单方式。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Genies found an Eden AI key where it was started, so your genies can think at Eden AI right away. "
                    + "Or have Genies set up a model on this computer instead: the simple way, below.";
                case GERMAN -> "Genies hat dort, wo es gestartet wurde, einen Eden-AI-Schlüssel gefunden, deine Dschinns können also sofort bei Eden AI denken. Oder lass Genies stattdessen ein Modell auf diesem Rechner einrichten: der einfache Weg, unten.";
                case SPANISH -> "Genies encontró una clave de Eden AI donde se inició, así que tus genios pueden pensar en Eden AI desde ya. O deja que Genies instale un modelo en este equipo: la forma sencilla, más abajo.";
                case JAPANESE -> "Genies を起動した環境で Eden AI のキーが見つかったので、ジーニーはすぐに Eden AI で考えられます。代わりに、このコンピューターにモデルを用意することもできます。下のかんたん設定をご覧ください。";
                case CHINESE -> "Genies 在启动环境中找到了 Eden AI 密钥，所以你的精灵现在就能借助 Eden AI 思考。也可以让 Genies 在这台电脑上配置模型：见下方的简单方式。";
            };
        }

        public String TO_THINK_GENIES_NEED_A_MODEL_GENIES_CAN_SET_ONE_UP_FOR_YOU() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "To answer, the agent needs a model. Oillamp - GUI can set one up for you, right here on this computer.";
                    case GERMAN -> "Zum Antworten braucht der Agent ein Modell. Oillamp - GUI kann dir eins einrichten, direkt hier auf diesem Rechner.";
                    case SPANISH -> "Para responder, el agente necesita un modelo. Oillamp - GUI puede instalarte uno aquí mismo, en este equipo.";
                    case JAPANESE -> "エージェントが回答するにはモデルが必要です。Oillamp - GUI が、このコンピューターにモデルを用意できます。";
                    case CHINESE -> "智能体需要模型才能回答。Oillamp - GUI 可以直接在这台电脑上为你配置一个。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "To think, genies need a model. Genies can set one up for you, right here on this computer.";
                case GERMAN -> "Zum Denken brauchen Dschinns ein Modell. Genies kann dir eins einrichten, direkt hier auf diesem Rechner.";
                case SPANISH -> "Para pensar, los genios necesitan un modelo. Genies puede instalarte uno aquí mismo, en este equipo.";
                case JAPANESE -> "ジーニーが考えるにはモデルが必要です。Genies が、このコンピューターにモデルを用意できます。";
                case CHINESE -> "精灵需要模型才能思考。Genies 可以直接在这台电脑上为你配置一个。";
            };
        }

        public String GENIES_THAT_ARE_AWAKE_ANSWER_WITH_A_NEW_MODEL_FROM_THEIR_NEXT_MESSAGE_ON() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Running sandboxes answer with a new model or key from their next message on. A new place or address reaches them when they next start, and so does everything for a sandbox that kept running while Oillamp - GUI was closed.";
                    case GERMAN -> "Laufende Sandboxes antworten ab ihrer nächsten Nachricht mit dem neuen Modell oder Schlüssel. Ein neuer Ort oder eine neue Adresse erreicht sie erst beim nächsten Start – ebenso alles für eine Sandbox, die weiterlief, während Oillamp - GUI geschlossen war.";
                    case SPANISH -> "Los sandboxes en marcha responden con el modelo o la clave nuevos a partir de su próximo mensaje. Un sitio o una dirección nuevos les llegan la próxima vez que se inicien, y lo mismo pasa con todo para un sandbox que siguió en marcha mientras Oillamp - GUI estaba cerrado.";
                    case JAPANESE -> "起動中のサンドボックスは、次のメッセージから新しいモデルとキーで答えます。場所・アドレスの変更は次に起動したときに反映されます。Oillamp - GUI を閉じている間も動いていたサンドボックスには、すべての変更が次に起動したときに反映されます。";
                    case CHINESE -> "运行中的沙箱会从下一条消息起使用新模型或新密钥回答。新的位置或地址要等它们下次启动时才生效；对于在 Oillamp - GUI 关闭期间仍在运行的沙箱，所有更改也都要等下次启动才生效。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Genies that are awake answer with a new model or key from their next message on. "
                    + "A new place or address reaches them when they next wake, and so does "
                    + "everything for a genie that kept running while Genies was closed.";
                case GERMAN -> "Wache Dschinns antworten ab ihrer nächsten Nachricht mit dem neuen Modell oder Schlüssel. Ein neuer Ort oder eine neue Adresse erreicht sie erst beim nächsten Aufwachen – ebenso alles für einen Dschinn, der weiterlief, während Genies geschlossen war.";
                case SPANISH -> "Los genios despiertos responden con el modelo o la clave nuevos a partir de su próximo mensaje. Un sitio o una dirección nuevos les llegan la próxima vez que despierten, y lo mismo pasa con todo para un genio que siguió en marcha mientras Genies estaba cerrado.";
                case JAPANESE -> "起きているジーニーは、次のメッセージから新しいモデルとキーで答えます。場所・アドレスの変更は次に起きたときに反映されます。Genies を閉じている間も動いていたジーニーには、すべての変更が次に起きたときに反映されます。";
                case CHINESE -> "醒着的精灵会从下一条消息起使用新模型或新密钥回答。新的位置或地址要等它们下次醒来时才生效；对于在 Genies 关闭期间仍在运行的精灵，所有更改也都要等下次醒来才生效。";
            };
        }

        public String A_MODELS_NAME_HAS_NO_SPACES_AND_ONLY_PLAIN_LETTERS_DIGITS_AND_SIGNS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A model's name has no spaces and only plain letters, digits and signs, such as azure/gpt-6.1-sol.";
                case GERMAN -> "Der Name eines Modells hat keine Leerzeichen, nur einfache Buchstaben, Ziffern und Zeichen, etwa azure/gpt-6.1-sol.";
                case SPANISH -> "El nombre de un modelo no lleva espacios, solo letras sencillas, cifras y signos, como azure/gpt-6.1-sol.";
                case JAPANESE -> "モデル名には空白を含めず、半角の英字・数字・記号だけを使います。例：azure/gpt-6.1-sol";
                case CHINESE -> "模型名称不能包含空格，只能使用半角字母、数字和符号，例如 azure/gpt-6.1-sol。";
            };
        }

        public String NAME_THE_MODEL_THE_GENIES_SHOULD_USE_LOOK_UP_SHOWS_EDEN_AIS_LIST() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Name the model the sandboxes should use; Look up shows Eden AI's list.";
                    case GERMAN -> "Gib das Modell an, das die Sandboxes nutzen sollen; „Nachsehen“ zeigt die Liste von Eden AI.";
                    case SPANISH -> "Indica el modelo que deben usar los sandboxes; «Consultar» muestra la lista de Eden AI.";
                    case JAPANESE -> "サンドボックスが使うモデルを指定してください。「一覧を取得」で Eden AI のモデル一覧を表示します。";
                    case CHINESE -> "请填写沙箱要使用的模型；点击“查询”可查看 Eden AI 的模型列表。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Name the model the genies should use; Look up shows Eden AI's list.";
                case GERMAN -> "Gib das Modell an, das die Dschinns nutzen sollen; „Nachsehen“ zeigt die Liste von Eden AI.";
                case SPANISH -> "Indica el modelo que deben usar los genios; «Consultar» muestra la lista de Eden AI.";
                case JAPANESE -> "ジーニーが使うモデルを指定してください。「一覧を取得」で Eden AI のモデル一覧を表示します。";
                case CHINESE -> "请填写精灵要使用的模型；点击“查询”可查看 Eden AI 的模型列表。";
            };
        }

        public String ENTER_A_KEY_OR_USE_THE_ONE_IN(String variable) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Enter a key, or use the one in " + variable + ".";
                case GERMAN -> "Gib einen Schlüssel ein, oder nimm den aus " + variable + ".";
                case SPANISH -> "Introduce una clave, o usa la de " + variable + ".";
                case JAPANESE -> "キーを入力するか、" + variable + " のキーを使ってください。";
                case CHINESE -> "请输入密钥，或使用 " + variable + " 中的密钥。";
            };
        }

        public String IS_NOT_SET_WHERE_GENIES_WAS_STARTED_ENTER_A_KEY_IN_THE_SETTINGS(String variable) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> variable + " is not set where Oillamp - GUI was started. Enter a key in the settings, or set it and start Oillamp - GUI again.";
                    case GERMAN -> variable + " ist dort nicht gesetzt, wo Oillamp - GUI gestartet wurde. Gib in den Einstellungen einen Schlüssel ein, oder setze die Variable und starte Oillamp - GUI neu.";
                    case SPANISH -> variable + " no está definida donde se inició Oillamp - GUI. Introduce una clave en los ajustes, o defínela y vuelve a iniciar Oillamp - GUI.";
                    case JAPANESE -> variable + " は Oillamp - GUI を起動した環境で設定されていません。設定でキーを入力するか、変数を設定して Oillamp - GUI を起動し直してください。";
                    case CHINESE -> "启动 Oillamp - GUI 的环境中未设置 " + variable + "。请在设置中输入密钥，或设置该变量后重新启动 Oillamp - GUI。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> variable + " is not set where Genies was started. Enter a key in the settings, or set it and start Genies again.";
                case GERMAN -> variable + " ist dort nicht gesetzt, wo Genies gestartet wurde. Gib in den Einstellungen einen Schlüssel ein, oder setze die Variable und starte Genies neu.";
                case SPANISH -> variable + " no está definida donde se inició Genies. Introduce una clave en los ajustes, o defínela y vuelve a iniciar Genies.";
                case JAPANESE -> variable + " は Genies を起動した環境で設定されていません。設定でキーを入力するか、変数を設定して Genies を起動し直してください。";
                case CHINESE -> "启动 Genies 的环境中未设置 " + variable + "。请在设置中输入密钥，或设置该变量后重新启动 Genies。";
            };
        }

        public String ENTER_THE_SERVERS_ADDRESS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Enter the server's address, such as https://ollama.example.com/v1.";
                case GERMAN -> "Gib die Adresse des Servers ein, etwa https://ollama.example.com/v1.";
                case SPANISH -> "Introduce la dirección del servidor, como https://ollama.example.com/v1.";
                case JAPANESE -> "サーバーのアドレスを入力してください。例：https://ollama.example.com/v1";
                case CHINESE -> "请输入服务器地址，例如 https://ollama.example.com/v1。";
            };
        }

        public String NAME_THE_MODEL_AS_THE_SERVER_LISTS_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Name the model, as the server lists it; Look up shows its list.";
                case GERMAN -> "Gib das Modell so an, wie der Server es auflistet; „Nachsehen“ zeigt seine Liste.";
                case SPANISH -> "Indica el modelo tal como lo muestra el servidor; «Consultar» muestra su lista.";
                case JAPANESE -> "サーバーの一覧にあるとおりにモデル名を指定してください。「一覧を取得」で一覧を表示します。";
                case CHINESE -> "请按服务器列出的名称填写模型；点击“查询”可查看其列表。";
            };
        }

        public String A_MODEL_SERVER_ON_THIS_COMPUTER_IS_REACHED_AT_127_0_0_1_OR_LOCALHOST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A model server on this computer is reached at 127.0.0.1 or localhost, such as http://127.0.0.1:11434/v1.";
                case GERMAN -> "Einen Modellserver auf diesem Rechner erreichst du unter 127.0.0.1 oder localhost, etwa http://127.0.0.1:11434/v1.";
                case SPANISH -> "A un servidor de modelos de este equipo se llega por 127.0.0.1 o localhost, como http://127.0.0.1:11434/v1.";
                case JAPANESE -> "このコンピューター上のモデルサーバーには 127.0.0.1 か localhost で接続します。例：http://127.0.0.1:11434/v1";
                case CHINESE -> "这台电脑上的模型服务器可通过 127.0.0.1 或 localhost 访问，例如 http://127.0.0.1:11434/v1。";
            };
        }

        public String NAME_THE_MODEL_AS_THE_MODEL_SERVER_LISTS_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Name the model, as the model server lists it; Look up shows its list.";
                case GERMAN -> "Gib das Modell so an, wie der Modellserver es auflistet; „Nachsehen“ zeigt seine Liste.";
                case SPANISH -> "Indica el modelo tal como lo muestra el servidor de modelos; «Consultar» muestra su lista.";
                case JAPANESE -> "モデルサーバーの一覧にあるとおりにモデル名を指定してください。「一覧を取得」で一覧を表示します。";
                case CHINESE -> "请按模型服务器列出的名称填写模型；点击“查询”可查看其列表。";
            };
        }

        public String THE_ADDRESS_SHOULD_LOOK_LIKE_AN_ADDRESS_OF_A_MODEL_SERVER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The address should look like https://ollama.example.com/v1 or http://127.0.0.1:11434/v1.";
                case GERMAN -> "Die Adresse sollte aussehen wie https://ollama.example.com/v1 oder http://127.0.0.1:11434/v1.";
                case SPANISH -> "La dirección debería parecerse a https://ollama.example.com/v1 o http://127.0.0.1:11434/v1.";
                case JAPANESE -> "アドレスは https://ollama.example.com/v1 や http://127.0.0.1:11434/v1 のような形式にしてください。";
                case CHINESE -> "地址应类似于 https://ollama.example.com/v1 或 http://127.0.0.1:11434/v1。";
            };
        }

        public String THE_ADDRESS_SHOULD_BE_A_SCHEME_A_HOST_AND_PERHAPS_A_PORT_AND_A_PATH() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The address should be a scheme, a host, and perhaps a port and a path, such as https://ollama.example.com/v1 or http://127.0.0.1:11434/v1.";
                case GERMAN -> "Die Adresse besteht aus einem Schema, einem Host und gegebenenfalls einem Port und einem Pfad, etwa https://ollama.example.com/v1 oder http://127.0.0.1:11434/v1.";
                case SPANISH -> "La dirección debe tener un esquema, un host y, si acaso, un puerto y una ruta, como https://ollama.example.com/v1 o http://127.0.0.1:11434/v1.";
                case JAPANESE -> "アドレスは、スキームとホスト、必要ならポートとパスで構成します。例：https://ollama.example.com/v1、http://127.0.0.1:11434/v1";
                case CHINESE -> "地址应由协议、主机名，以及可选的端口和路径组成，例如 https://ollama.example.com/v1 或 http://127.0.0.1:11434/v1。";
            };
        }

        public String THE_KEY_IS_SENT_TO_THE_SERVER_SO_IT_MUST_USE_HTTPS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The key is sent to the server, so it must use https:// (http:// only on this computer).";
                case GERMAN -> "Der Schlüssel wird an den Server geschickt, darum muss er https:// verwenden (http:// nur auf diesem Rechner).";
                case SPANISH -> "La clave se envía al servidor, así que debe usar https:// (http:// solo en este equipo).";
                case JAPANESE -> "キーはサーバーに送られるため、https:// を使う必要があります（http:// はこのコンピューター上の場合のみ）。";
                case CHINESE -> "密钥会发送给服务器，因此必须使用 https://（仅在本机时可用 http://）。";
            };
        }

        public String INSTALL_OLLAMA_AND_GET(String wanted) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Install Ollama and get " + wanted;
                case GERMAN -> "Ollama installieren und " + wanted + " holen";
                case SPANISH -> "Instalar Ollama y descargar " + wanted;
                case JAPANESE -> "Ollama をインストールして " + wanted + " を入手";
                case CHINESE -> "安装 Ollama 并获取 " + wanted;
            };
        }

        public String GET(String wanted) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Get " + wanted;
                case GERMAN -> wanted + " holen";
                case SPANISH -> "Descargar " + wanted;
                case JAPANESE -> wanted + " を入手";
                case CHINESE -> "获取 " + wanted;
            };
        }

        public String USE_MODEL(String wanted) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Use " + wanted;
                case GERMAN -> wanted + " verwenden";
                case SPANISH -> "Usar " + wanted;
                case JAPANESE -> wanted + " を使う";
                case CHINESE -> "使用 " + wanted;
            };
        }

        public String GENIES_IS_LOOKING_WHETHER_OLLAMA_IS_ON_THIS_COMPUTER() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI is checking whether Ollama is on this computer…";
                    case GERMAN -> "Oillamp - GUI schaut, ob Ollama auf diesem Rechner ist…";
                    case SPANISH -> "Oillamp - GUI está comprobando si Ollama está en este equipo…";
                    case JAPANESE -> "Oillamp - GUI が、このコンピューターに Ollama があるか確認しています…";
                    case CHINESE -> "Oillamp - GUI 正在检查这台电脑上是否装有 Ollama…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies is looking whether Ollama is on this computer…";
                case GERMAN -> "Genies schaut, ob Ollama auf diesem Rechner ist…";
                case SPANISH -> "Genies está comprobando si Ollama está en este equipo…";
                case JAPANESE -> "Genies が、このコンピューターに Ollama があるか確認しています…";
                case CHINESE -> "Genies 正在检查这台电脑上是否装有 Ollama…";
            };
        }

        public String OLLAMA_RUNS_ON_THIS_COMPUTER(String version) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama " + version + " runs on this computer.";
                case GERMAN -> "Ollama " + version + " läuft auf diesem Rechner.";
                case SPANISH -> "Ollama " + version + " funciona en este equipo.";
                case JAPANESE -> "このコンピューターで Ollama " + version + " が動いています。";
                case CHINESE -> "这台电脑上正在运行 Ollama " + version + "。";
            };
        }

        public String OLLAMA_IS_INSTALLED_GENIES_STARTS_IT_WHEN_THE_GENIES_NEED_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Ollama is installed; Oillamp - GUI starts it when the sandboxes need it.";
                    case GERMAN -> "Ollama ist installiert; Oillamp - GUI startet es, wenn die Sandboxes es brauchen.";
                    case SPANISH -> "Ollama está instalado; Oillamp - GUI lo inicia cuando los sandboxes lo necesitan.";
                    case JAPANESE -> "Ollama はインストール済みです。サンドボックスが必要とするときに Oillamp - GUI が起動します。";
                    case CHINESE -> "Ollama 已安装；沙箱需要时 Oillamp - GUI 会启动它。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama is installed; Genies starts it when the genies need it.";
                case GERMAN -> "Ollama ist installiert; Genies startet es, wenn die Dschinns es brauchen.";
                case SPANISH -> "Ollama está instalado; Genies lo inicia cuando los genios lo necesitan.";
                case JAPANESE -> "Ollama はインストール済みです。ジーニーが必要とするときに Genies が起動します。";
                case CHINESE -> "Ollama 已安装；精灵需要时 Genies 会启动它。";
            };
        }

        public String OLLAMA_IS_NOT_INSTALLED_YET_GENIES_INSTALLS_IT_FOR_YOU() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH ->
                        "Ollama is not installed yet. Oillamp - GUI installs it for you alone, without a password: "
                        + "a download of about 1.6 GB. Ollama keeps its models in ~/.ollama.";
                    case GERMAN -> "Ollama ist noch nicht installiert. Oillamp - GUI installiert es nur für dich, ohne Passwort: ein Download von etwa 1,6 GB. Seine Modelle legt Ollama in ~/.ollama ab.";
                    case SPANISH -> "Ollama aún no está instalado. Oillamp - GUI lo instala solo para ti, sin contraseña: son unos 1,6 GB de descarga. Ollama guarda sus modelos en ~/.ollama.";
                    case JAPANESE -> "Ollama はまだインストールされていません。Oillamp - GUI があなた専用にインストールします。パスワードは不要で、ダウンロードは約 1.6 GB です。Ollama はモデルを ~/.ollama に保存します。";
                    case CHINESE -> "尚未安装 Ollama。Oillamp - GUI 会为你安装，仅供你自己使用，无需密码：需要下载约 1.6 GB。Ollama 会把模型保存在 ~/.ollama。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Ollama is not installed yet. Genies installs it for you alone, without a password: "
                    + "a download of about 1.6 GB. Ollama keeps its models in ~/.ollama.";
                case GERMAN -> "Ollama ist noch nicht installiert. Genies installiert es nur für dich, ohne Passwort: ein Download von etwa 1,6 GB. Seine Modelle legt Ollama in ~/.ollama ab.";
                case SPANISH -> "Ollama aún no está instalado. Genies lo instala solo para ti, sin contraseña: son unos 1,6 GB de descarga. Ollama guarda sus modelos en ~/.ollama.";
                case JAPANESE -> "Ollama はまだインストールされていません。Genies があなた専用にインストールします。パスワードは不要で、ダウンロードは約 1.6 GB です。Ollama はモデルを ~/.ollama に保存します。";
                case CHINESE -> "尚未安装 Ollama。Genies 会为你安装，仅供你自己使用，无需密码：需要下载约 1.6 GB。Ollama 会把模型保存在 ~/.ollama。";
            };
        }

        public String GENIES_COULD_NOT_READ_HOW_MUCH_MEMORY_THIS_COMPUTER_HAS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI could not read how much memory this computer has.";
                    case GERMAN -> "Oillamp - GUI konnte nicht herausfinden, wie viel Arbeitsspeicher dieser Rechner hat.";
                    case SPANISH -> "Oillamp - GUI no pudo averiguar cuánta memoria tiene este equipo.";
                    case JAPANESE -> "Oillamp - GUI は、このコンピューターのメモリ容量を読み取れませんでした。";
                    case CHINESE -> "Oillamp - GUI 无法读取这台电脑的内存大小。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies could not read how much memory this computer has.";
                case GERMAN -> "Genies konnte nicht herausfinden, wie viel Arbeitsspeicher dieser Rechner hat.";
                case SPANISH -> "Genies no pudo averiguar cuánta memoria tiene este equipo.";
                case JAPANESE -> "Genies は、このコンピューターのメモリ容量を読み取れませんでした。";
                case CHINESE -> "Genies 无法读取这台电脑的内存大小。";
            };
        }

        public String MEMORY_AND_NO_GRAPHICS_CARD_A_MODEL_CAN_RUN_ON(String memory) {
            return switch (lang.spoken()) {
                case ENGLISH -> memory + " of memory, and no graphics card a model can run on.";
                case GERMAN -> memory + " Arbeitsspeicher und keine Grafikkarte, auf der ein Modell laufen kann.";
                case SPANISH -> memory + " de memoria, y ninguna tarjeta gráfica en la que pueda funcionar un modelo.";
                case JAPANESE -> "メモリ " + memory + "。モデルを動かせるグラフィックカードはありません。";
                case CHINESE -> "内存 " + memory + "，没有可运行模型的显卡。";
            };
        }

        public String MEMORY_AND_THE_GRAPHICS_CARD(String memory, String card, String cardMemory) {
            return switch (lang.spoken()) {
                case ENGLISH -> memory + " of memory, and the graphics card " + card + " with " + cardMemory + ".";
                case GERMAN -> memory + " Arbeitsspeicher und die Grafikkarte " + card + " mit " + cardMemory + ".";
                case SPANISH -> memory + " de memoria, y la tarjeta gráfica " + card + " con " + cardMemory + ".";
                case JAPANESE -> "メモリ " + memory + "、グラフィックカード " + card + "（" + cardMemory + "）。";
                case CHINESE -> "内存 " + memory + "，显卡 " + card + "（显存 " + cardMemory + "）。";
            };
        }

        public String ABOUT_SO_MUCH_TO_DOWNLOAD(String size) {
            return switch (lang.spoken()) {
                case ENGLISH -> "About " + size + " to download.";
                case GERMAN -> "Etwa " + size + " zum Herunterladen.";
                case SPANISH -> "Unos " + size + " de descarga.";
                case JAPANESE -> "ダウンロードは約 " + size + " です。";
                case CHINESE -> "需要下载约 " + size + "。";
            };
        }

        public String IT_IS_ON_THIS_COMPUTER_ALREADY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It is on this computer already.";
                case GERMAN -> "Es ist schon auf diesem Rechner.";
                case SPANISH -> "Ya está en este equipo.";
                case JAPANESE -> "すでにこのコンピューターにあります。";
                case CHINESE -> "它已在这台电脑上。";
            };
        }

        public String WHILE_IT_RUNS_IT_TAKES_SO_MUCH_MEMORY_AND_SO_MUCH_IS_FREE(String need, String free) {
            return switch (lang.spoken()) {
                case ENGLISH -> "While it runs, it takes about " + need + " of memory; " + free + " are free now.";
                case GERMAN -> "Im Betrieb braucht es etwa " + need + " Arbeitsspeicher; gerade sind " + free + " frei.";
                case SPANISH -> "Mientras funciona, ocupa unos " + need + " de memoria; ahora hay " + free + " libres.";
                case JAPANESE -> "動作中は約 " + need + " のメモリーを使います。現在の空きは " + free + " です。";
                case CHINESE -> "运行时约占用 " + need + " 内存；目前空闲 " + free + "。";
            };
        }

        public String ITS_NAME_DOES_NOT_SAY_HOW_LARGE_IT_IS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Its name does not say how large it is, so Oillamp - GUI cannot tell how well it runs here.";
                    case GERMAN -> "Sein Name verrät nicht, wie groß es ist, deshalb kann Oillamp - GUI nicht sagen, wie gut es hier läuft.";
                    case SPANISH -> "Su nombre no dice qué tamaño tiene, así que Oillamp - GUI no puede saber lo bien que funcionará aquí.";
                    case JAPANESE -> "名前からサイズがわからないため、ここでどの程度快適に動くか Oillamp - GUI には判断できません。";
                    case CHINESE -> "从名称看不出它的大小，所以 Oillamp - GUI 无法判断它在这里的运行效果。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Its name does not say how large it is, so Genies cannot tell how well it runs here.";
                case GERMAN -> "Sein Name verrät nicht, wie groß es ist, deshalb kann Genies nicht sagen, wie gut es hier läuft.";
                case SPANISH -> "Su nombre no dice qué tamaño tiene, así que Genies no puede saber lo bien que funcionará aquí.";
                case JAPANESE -> "名前からサイズがわからないため、ここでどの程度快適に動くか Genies には判断できません。";
                case CHINESE -> "从名称看不出它的大小，所以 Genies 无法判断它在这里的运行效果。";
            };
        }

        public String IT_RUNS_ON_THE_GRAPHICS_CARD_SO_IT_ANSWERS_QUICKLY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It runs on the graphics card, so it answers quickly.";
                case GERMAN -> "Es läuft auf der Grafikkarte und antwortet daher schnell.";
                case SPANISH -> "Funciona en la tarjeta gráfica, así que responde rápido.";
                case JAPANESE -> "グラフィックカードで動くので、すばやく答えます。";
                case CHINESE -> "它在显卡上运行，所以回答很快。";
            };
        }

        public String IT_RUNS_ON_THE_PROCESSOR_AND_ITS_FIRST_ANSWER_TAKES_LONGEST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It runs on the processor. Its first answer can take several minutes, later ones come sooner.";
                case GERMAN -> "Es läuft auf dem Prozessor. Seine erste Antwort kann einige Minuten dauern, spätere kommen schneller.";
                case SPANISH -> "Funciona en el procesador. Su primera respuesta puede tardar varios minutos; las siguientes llegan antes.";
                case JAPANESE -> "プロセッサーで動きます。最初の回答には数分かかることがありますが、その後は早くなります。";
                case CHINESE -> "它在处理器上运行。第一次回答可能需要几分钟，之后会更快。";
            };
        }

        public String IT_RUNS_ON_THE_PROCESSOR_SO_IT_ANSWERS_SLOWLY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It runs on the processor, so it answers slowly.";
                case GERMAN -> "Es läuft auf dem Prozessor und antwortet daher langsam.";
                case SPANISH -> "Funciona en el procesador, así que responde despacio.";
                case JAPANESE -> "プロセッサーで動くため、答えるのに時間がかかります。";
                case CHINESE -> "它在处理器上运行，所以回答较慢。";
            };
        }

        public String IT_RUNS_PARTLY_ON_THE_GRAPHICS_CARD_AT_A_FAIR_PACE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It runs partly on the graphics card and partly on the processor, at a fair pace.";
                case GERMAN -> "Es läuft teils auf der Grafikkarte, teils auf dem Prozessor, in ordentlichem Tempo.";
                case SPANISH -> "Funciona en parte en la tarjeta gráfica y en parte en el procesador, a buen ritmo.";
                case JAPANESE -> "一部はグラフィックカード、残りはプロセッサーで動き、ほどよい速さで答えます。";
                case CHINESE -> "它一部分在显卡上、一部分在处理器上运行，速度尚可。";
            };
        }

        public String IT_RUNS_PARTLY_ON_THE_GRAPHICS_CARD_SO_IT_ANSWERS_SLOWLY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "It runs partly on the graphics card and partly on the processor, so it answers slowly.";
                case GERMAN -> "Es läuft teils auf der Grafikkarte, teils auf dem Prozessor und antwortet daher langsam.";
                case SPANISH -> "Funciona en parte en la tarjeta gráfica y en parte en el procesador, así que responde despacio.";
                case JAPANESE -> "一部はグラフィックカード、残りはプロセッサーで動くため、答えるのに時間がかかります。";
                case CHINESE -> "它一部分在显卡上、一部分在处理器上运行，所以回答较慢。";
            };
        }

        public String ITS_N_GRAM_TABLES_STAY_ON_THE_DISK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Its n-gram tables do not fit in memory, so they stay on the disk, which slows it only a little.";
                case GERMAN -> "Seine N-Gramm-Tabellen passen nicht in den Arbeitsspeicher und bleiben auf der Festplatte, was es nur wenig bremst.";
                case SPANISH -> "Sus tablas de n-gramas no caben en la memoria, así que se quedan en el disco, lo que apenas lo frena.";
                case JAPANESE -> "n-gram テーブルはメモリーに収まらないためディスクに置かれますが、速度への影響はわずかです。";
                case CHINESE -> "它的 n-gram 表放不进内存，因此留在磁盘上，对速度影响很小。";
            };
        }

        public String GUESSED_FROM_ITS_NAME() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI guessed this from its name.";
                    case GERMAN -> "Das schätzt Oillamp - GUI anhand seines Namens.";
                    case SPANISH -> "Oillamp - GUI lo estima a partir de su nombre.";
                    case JAPANESE -> "これは名前からの推測です。";
                    case CHINESE -> "这是 Oillamp - GUI 根据名称作出的估计。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies guessed this from its name.";
                case GERMAN -> "Das schätzt Genies anhand seines Namens.";
                case SPANISH -> "Genies lo estima a partir de su nombre.";
                case JAPANESE -> "これは名前からの推測です。";
                case CHINESE -> "这是 Genies 根据名称作出的估计。";
            };
        }

        public String LOOK_FOR_NEW_MODELS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Look for new models";
                case GERMAN -> "Nach neuen Modellen sehen";
                case SPANISH -> "Buscar modelos nuevos";
                case JAPANESE -> "新しいモデルを探す";
                case CHINESE -> "查找新模型";
            };
        }

        public String ASK_OLLAMA_COM_FOR_ITS_NEWEST_MODELS_AND_WHETHER_A_NEWER_OLLAMA_IS_OUT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Asks ollama.com for its newest models, and whether a newer Ollama is out.";
                case GERMAN -> "Fragt ollama.com nach den neuesten Modellen und danach, ob es ein neueres Ollama gibt.";
                case SPANISH -> "Pregunta a ollama.com por sus modelos más nuevos y si hay un Ollama más reciente.";
                case JAPANESE -> "ollama.com に最新のモデルと、新しい Ollama が出ているかを問い合わせます。";
                case CHINESE -> "向 ollama.com 查询最新的模型，以及是否有更新的 Ollama。";
            };
        }

        public String UPDATE_OLLAMA_TO(String version) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Update Ollama to " + version;
                case GERMAN -> "Ollama auf " + version + " aktualisieren";
                case SPANISH -> "Actualizar Ollama a la " + version;
                case JAPANESE -> "Ollama を " + version + " に更新";
                case CHINESE -> "将 Ollama 更新到 " + version;
            };
        }

        public String OLLAMA_IS_OUT_UPDATE_IT_THE_WAY_YOU_INSTALLED_IT(String version) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ollama " + version + " is out. Update it the way you installed it.";
                case GERMAN -> "Ollama " + version + " ist erschienen. Aktualisiere es so, wie du es installiert hast.";
                case SPANISH -> "Ya está disponible Ollama " + version + ". Actualízalo del mismo modo en que lo instalaste.";
                case JAPANESE -> "Ollama " + version + " が公開されています。インストールしたときと同じ方法で更新してください。";
                case CHINESE -> "Ollama " + version + " 已发布。请用安装它时的方式更新。";
            };
        }

        public String ANOTHER_OLLAMA_ANSWERS_ON_THIS_COMPUTER_UPDATE_IT_THE_WAY_IT_WAS_INSTALLED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Another Ollama, which Oillamp - GUI did not install, answers on this computer. Update that one the way it was installed.";
                    case GERMAN -> "Ein anderes Ollama, das Oillamp - GUI nicht installiert hat, antwortet auf diesem Computer. Aktualisiere es so, wie es installiert wurde.";
                    case SPANISH -> "Responde otro Ollama en este equipo que Oillamp - GUI no instaló. Actualízalo del mismo modo en que se instaló.";
                    case JAPANESE -> "Oillamp - GUI がインストールしていない別の Ollama がこのコンピューターで応答しています。インストールしたときと同じ方法で更新してください。";
                    case CHINESE -> "这台电脑上有另一个不是 Oillamp - GUI 安装的 Ollama 在响应。请用安装它时的方式更新它。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Another Ollama, which Genies did not install, answers on this computer. Update that one the way it was installed.";
                case GERMAN -> "Ein anderes Ollama, das Genies nicht installiert hat, antwortet auf diesem Computer. Aktualisiere es so, wie es installiert wurde.";
                case SPANISH -> "Responde otro Ollama en este equipo que Genies no instaló. Actualízalo del mismo modo en que se instaló.";
                case JAPANESE -> "Genies がインストールしていない別の Ollama がこのコンピューターで応答しています。インストールしたときと同じ方法で更新してください。";
                case CHINESE -> "这台电脑上有另一个不是 Genies 安装的 Ollama 在响应。请用安装它时的方式更新它。";
            };
        }

        public String OLLAMA_STILL_SAYS_IT_IS_VERSION(String version) {
            return switch (lang.spoken()) {
                case ENGLISH -> "After updating, Ollama still says it is version " + version + ".";
                case GERMAN -> "Nach dem Aktualisieren meldet Ollama noch immer die Version " + version + ".";
                case SPANISH -> "Tras actualizarlo, Ollama sigue diciendo que es la versión " + version + ".";
                case JAPANESE -> "更新後も Ollama はバージョン " + version + " のままです。";
                case CHINESE -> "更新后 Ollama 仍显示版本为 " + version + "。";
            };
        }

        public String STOPPING_OLLAMA_TO_UPDATE_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stopping Ollama, to update it.";
                case GERMAN -> "Halte Ollama an, um es zu aktualisieren.";
                case SPANISH -> "Deteniendo Ollama para actualizarlo.";
                case JAPANESE -> "更新のため Ollama を停止しています。";
                case CHINESE -> "正在停止 Ollama 以便更新。";
            };
        }

        public String UPDATE_OLLAMA() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Update Ollama";
                case GERMAN -> "Ollama aktualisieren";
                case SPANISH -> "Actualizar Ollama";
                case JAPANESE -> "Ollama を更新";
                case CHINESE -> "更新 Ollama";
            };
        }

        public String GENIES_THAT_ARE_AWAKE_USE_OLLAMA_UPDATING_STOPS_IT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Running sandboxes use Ollama. Once the new Ollama is downloaded, updating stops the old one for a moment, which breaks off what they are writing just then.";
                    case GERMAN -> "Laufende Sandboxes nutzen Ollama. Sobald das neue Ollama heruntergeladen ist, hält das Aktualisieren das alte kurz an und bricht ab, was sie gerade schreiben.";
                    case SPANISH -> "Los sandboxes en marcha usan Ollama. Cuando el nuevo Ollama esté descargado, actualizar detiene el antiguo un momento e interrumpe lo que estén escribiendo.";
                    case JAPANESE -> "起動中のサンドボックスが Ollama を使っています。新しい Ollama のダウンロード後、更新のため古い Ollama を一時停止するので、その時に書いている内容は中断されます。";
                    case CHINESE -> "有运行中的沙箱正在使用 Ollama。新的 Ollama 下载完成后，更新会让旧的短暂停止，并打断它们当时正在写的内容。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies that are awake use Ollama. Once the new Ollama is downloaded, updating stops the old one for a moment, which breaks off what they are writing just then.";
                case GERMAN -> "Wache Genies nutzen Ollama. Sobald das neue Ollama heruntergeladen ist, hält das Aktualisieren das alte kurz an und bricht ab, was sie gerade schreiben.";
                case SPANISH -> "Hay genios despiertos que usan Ollama. Cuando el nuevo Ollama esté descargado, actualizar detiene el antiguo un momento e interrumpe lo que estén escribiendo.";
                case JAPANESE -> "起きているジーニーが Ollama を使っています。新しい Ollama のダウンロード後、更新のため古い Ollama を一時停止するので、その時に書いている内容は中断されます。";
                case CHINESE -> "有醒着的精灵正在使用 Ollama。新的 Ollama 下载完成后，更新会让旧的短暂停止，并打断它们当时正在写的内容。";
            };
        }

        public String UPDATE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Update";
                case GERMAN -> "Aktualisieren";
                case SPANISH -> "Actualizar";
                case JAPANESE -> "更新";
                case CHINESE -> "更新";
            };
        }

        public String NOT_NOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Not now";
                case GERMAN -> "Jetzt nicht";
                case SPANISH -> "Ahora no";
                case JAPANESE -> "今はしない";
                case CHINESE -> "暂不";
            };
        }

        public String QUICK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "quick";
                case GERMAN -> "schnell";
                case SPANISH -> "rápido";
                case JAPANESE -> "速い";
                case CHINESE -> "快";
            };
        }

        public String FAIR_PACE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "fair pace";
                case GERMAN -> "ordentlich";
                case SPANISH -> "buen ritmo";
                case JAPANESE -> "ほどよい";
                case CHINESE -> "尚可";
            };
        }

        public String SLOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "slow";
                case GERMAN -> "langsam";
                case SPANISH -> "lento";
                case JAPANESE -> "遅い";
                case CHINESE -> "慢";
            };
        }

        public String TOO_LARGE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "too large";
                case GERMAN -> "zu groß";
                case SPANISH -> "demasiado grande";
                case JAPANESE -> "大きすぎる";
                case CHINESE -> "太大";
            };
        }

        public String PARAMETERS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Parameters";
                case GERMAN -> "Parameter";
                case SPANISH -> "Parámetros";
                case JAPANESE -> "パラメーター";
                case CHINESE -> "参数";
            };
        }

        public String DOWNLOAD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Download";
                case GERMAN -> "Download";
                case SPANISH -> "Descarga";
                case JAPANESE -> "ダウンロード";
                case CHINESE -> "下载";
            };
        }

        public String RUNS_HERE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Runs here";
                case GERMAN -> "Läuft hier";
                case SPANISH -> "Aquí";
                case JAPANESE -> "この PC で";
                case CHINESE -> "本机运行";
            };
        }

        public String DOWNLOADED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "downloaded";
                case GERMAN -> "heruntergeladen";
                case SPANISH -> "descargado";
                case JAPANESE -> "ダウンロード済み";
                case CHINESE -> "已下载";
            };
        }

        public String SUGGESTED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "suggested";
                case GERMAN -> "empfohlen";
                case SPANISH -> "sugerido";
                case JAPANESE -> "おすすめ";
                case CHINESE -> "推荐";
            };
        }

        public String NO_MODEL_MATCHES_GENIES_TAKES_WHAT_YOU_TYPED() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "No model matches. Oillamp - GUI takes the name as you typed it.";
                    case GERMAN -> "Kein Modell passt. Oillamp - GUI nimmt den Namen so, wie du ihn eingegeben hast.";
                    case SPANISH -> "Ningún modelo coincide. Oillamp - GUI usa el nombre tal como lo escribiste.";
                    case JAPANESE -> "一致するモデルはありません。入力した名前をそのまま使います。";
                    case CHINESE -> "没有匹配的模型。Oillamp - GUI 将按你输入的名称使用。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "No model matches. Genies takes the name as you typed it.";
                case GERMAN -> "Kein Modell passt. Genies nimmt den Namen so, wie du ihn eingegeben hast.";
                case SPANISH -> "Ningún modelo coincide. Genies usa el nombre tal como lo escribiste.";
                case JAPANESE -> "一致するモデルはありません。入力した名前をそのまま使います。";
                case CHINESE -> "没有匹配的模型。Genies 将按你输入的名称使用。";
            };
        }

        public String TYPE_A_COLON_AFTER_A_MODEL_FOR_ALL_OF_ITS_QUANTISATIONS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Type a colon, as in qwen3:, to see all sizes of a model.";
                case GERMAN -> "Ein Doppelpunkt, etwa qwen3:, zeigt alle Größen eines Modells.";
                case SPANISH -> "Con dos puntos, como qwen3:, ves todos los tamaños de un modelo.";
                case JAPANESE -> "qwen3: のようにコロンを付けると、全サイズを表示します。";
                case CHINESE -> "输入冒号（如 qwen3:）可查看模型的全部大小。";
            };
        }

        public String RUNNING_IT_NEEDS_MORE_MEMORY_THAN_THIS_COMPUTER_CAN_SPARE(String need) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Running, it needs about " + need + " of memory, more than this computer can spare: it may not load, or be very slow.";
                case GERMAN -> "Im Betrieb braucht es etwa " + need + " Arbeitsspeicher, mehr als dieser Rechner erübrigen kann: Es lädt vielleicht nicht, oder ist sehr langsam.";
                case SPANISH -> "Para funcionar necesita unos " + need + " de memoria, más de lo que este equipo puede dedicarle: puede que no cargue, o que vaya muy lento.";
                case JAPANESE -> "動かすには約 " + need + " のメモリが必要で、このコンピューターで使える量を超えています。読み込めないか、非常に遅くなるかもしれません。";
                case CHINESE -> "运行时大约需要 " + need + " 内存，超出了这台电脑能腾出的容量：可能无法加载，或者会非常慢。";
            };
        }
    }

    /// The words of a genie's Schedule page: when jobs wake the genie, and what they did.
    public record SchedulePage(Lang lang) {
        public String THE_SCHEDULE_COULD_NOT_BE_READ(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The schedule could not be read: " + reason;
                case GERMAN -> "Der Zeitplan ließ sich nicht lesen: " + reason;
                case SPANISH -> "No se pudo leer la programación: " + reason;
                case JAPANESE -> "スケジュールを読み込めませんでした：" + reason;
                case CHINESE -> "无法读取计划：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_ADD_IT(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not add it: " + reason;
                case GERMAN -> "oillamp konnte den Auftrag nicht hinzufügen: " + reason;
                case SPANISH -> "oillamp no pudo añadir la tarea: " + reason;
                case JAPANESE -> "oillamp はジョブを追加できませんでした：" + reason;
                case CHINESE -> "oillamp 无法添加任务：" + reason;
            };
        }

        public String THE_JOB_COULD_NOT_BE_REMOVED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The job could not be removed: " + reason;
                case GERMAN -> "Der Auftrag ließ sich nicht entfernen: " + reason;
                case SPANISH -> "No se pudo quitar la tarea: " + reason;
                case JAPANESE -> "ジョブを削除できませんでした：" + reason;
                case CHINESE -> "无法删除任务：" + reason;
            };
        }

        public String THE_JOB_COULD_NOT_BE_SWITCHED_ON(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The job could not be switched on: " + reason;
                case GERMAN -> "Der Auftrag ließ sich nicht einschalten: " + reason;
                case SPANISH -> "No se pudo activar la tarea: " + reason;
                case JAPANESE -> "ジョブをオンにできませんでした：" + reason;
                case CHINESE -> "无法开启任务：" + reason;
            };
        }

        public String THE_JOB_COULD_NOT_BE_SWITCHED_OFF(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The job could not be switched off: " + reason;
                case GERMAN -> "Der Auftrag ließ sich nicht ausschalten: " + reason;
                case SPANISH -> "No se pudo desactivar la tarea: " + reason;
                case JAPANESE -> "ジョブをオフにできませんでした：" + reason;
                case CHINESE -> "无法关闭任务：" + reason;
            };
        }

        public String THE_SCHEDULE_COULD_NOT_BE_PAUSED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The schedule could not be paused: " + reason;
                case GERMAN -> "Der Zeitplan ließ sich nicht pausieren: " + reason;
                case SPANISH -> "No se pudo pausar la programación: " + reason;
                case JAPANESE -> "スケジュールを一時停止できませんでした：" + reason;
                case CHINESE -> "无法暂停计划：" + reason;
            };
        }

        public String THE_SCHEDULE_COULD_NOT_BE_RESUMED(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The schedule could not be resumed: " + reason;
                case GERMAN -> "Der Zeitplan ließ sich nicht fortsetzen: " + reason;
                case SPANISH -> "No se pudo reanudar la programación: " + reason;
                case JAPANESE -> "スケジュールを再開できませんでした：" + reason;
                case CHINESE -> "无法恢复计划：" + reason;
            };
        }

        public String PAUSED_NO_JOB_RUNS_UNTIL_YOU_RESUME_THE_SCHEDULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Paused. No job runs until you resume the schedule.";
                case GERMAN -> "Pausiert. Kein Auftrag läuft, bis du den Zeitplan fortsetzt.";
                case SPANISH -> "En pausa. No se ejecuta ninguna tarea hasta que reanudes la programación.";
                case JAPANESE -> "一時停止中です。スケジュールを再開するまで、ジョブは実行されません。";
                case CHINESE -> "已暂停。在你恢复计划之前，不会运行任何任务。";
            };
        }

        public String ON_JOBS_WAKE_IT_AT_THEIR_TIMES(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "On. Jobs start " + genie + " at their times, one after the other.";
                    case GERMAN -> "An. Aufträge starten " + genie + " zu ihren Zeiten, einer nach dem anderen.";
                    case SPANISH -> "Activada. Las tareas inician a " + genie + " a su hora, una tras otra.";
                    case JAPANESE -> "オン。ジョブはそれぞれの時刻に " + genie + " を起動し、一つずつ実行されます。";
                    case CHINESE -> "已开启。任务会按各自的时间依次启动 " + genie + "。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "On. Jobs wake " + genie + " at their times, one after the other.";
                case GERMAN -> "An. Aufträge wecken " + genie + " zu ihren Zeiten, einer nach dem anderen.";
                case SPANISH -> "Activada. Las tareas despiertan a " + genie + " a su hora, una tras otra.";
                case JAPANESE -> "オン。ジョブはそれぞれの時刻に " + genie + " を起こし、一つずつ実行されます。";
                case CHINESE -> "已开启。任务会按各自的时间依次唤醒 " + genie + "。";
            };
        }

        public String IS_WAKING_JOBS_RUN_ONCE_IT_IS_AWAKE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is starting. Jobs run once it is running.";
                    case GERMAN -> genie + " startet. Aufträge laufen, sobald es läuft.";
                    case SPANISH -> genie + " se está iniciando. Las tareas se ejecutan en cuanto esté en marcha.";
                    case JAPANESE -> genie + " を起動しています。実行中になるとジョブが実行されます。";
                    case CHINESE -> genie + " 正在启动。启动后就会运行任务。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is waking. Jobs run once it is awake.";
                case GERMAN -> genie + " wacht auf. Aufträge laufen, sobald er wach ist.";
                case SPANISH -> genie + " se está despertando. Las tareas se ejecutan en cuanto esté despierto.";
                case JAPANESE -> genie + " が起きようとしています。起きたらジョブが実行されます。";
                case CHINESE -> genie + " 正在醒来。醒来后就会运行任务。";
            };
        }

        public String IS_ASLEEP_JOBS_RUN_ONLY_WHILE_IT_IS_AWAKE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is stopped. Jobs run only while it is running; one whose time came meanwhile runs as soon as it starts.";
                    case GERMAN -> genie + " ist gestoppt. Aufträge laufen nur, solange es läuft; einer, dessen Zeit inzwischen gekommen ist, läuft, sobald es startet.";
                    case SPANISH -> genie + " está detenido. Las tareas solo se ejecutan mientras está en marcha; si a una le llega la hora entretanto, se ejecuta en cuanto se inicie.";
                    case JAPANESE -> genie + " は停止しています。ジョブは実行中だけ実行されます。停止中に時刻になったジョブは、起動するとすぐに実行されます。";
                    case CHINESE -> genie + " 已停止。任务只在它运行时运行；停止期间到点的任务会在它启动后立即运行。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is asleep. Jobs run only while it is awake; one whose time came meanwhile runs as soon as it wakes.";
                case GERMAN -> genie + " schläft. Aufträge laufen nur, solange er wach ist; einer, dessen Zeit inzwischen gekommen ist, läuft, sobald er aufwacht.";
                case SPANISH -> genie + " está dormido. Las tareas solo se ejecutan mientras está despierto; si a una le llega la hora entretanto, se ejecuta en cuanto despierte.";
                case JAPANESE -> genie + " は眠っています。ジョブは起きている間だけ実行されます。眠っている間に時刻になったジョブは、起きたらすぐに実行されます。";
                case CHINESE -> genie + " 正在休眠。任务只在它醒着时运行；休眠期间到点的任务会在它醒来后立即运行。";
            };
        }

        public String SCHEDULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Schedule";
                case GERMAN -> "Zeitplan";
                case SPANISH -> "Programación";
                case JAPANESE -> "スケジュール";
                case CHINESE -> "计划";
            };
        }

        public String WAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start sandbox";
                    case GERMAN -> "Sandbox starten";
                    case SPANISH -> "Iniciar sandbox";
                    case JAPANESE -> "サンドボックスを起動";
                    case CHINESE -> "启动沙箱";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Wake";
                case GERMAN -> "Wecken";
                case SPANISH -> "Despertar";
                case JAPANESE -> "起こす";
                case CHINESE -> "唤醒";
            };
        }

        public String JOBS_RUN_ONLY_WHILE_THE_GENIE_IS_AWAKE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Jobs run only while the sandbox is running";
                    case GERMAN -> "Aufträge laufen nur, solange die Sandbox läuft";
                    case SPANISH -> "Las tareas solo se ejecutan mientras el sandbox está en marcha";
                    case JAPANESE -> "ジョブはサンドボックスが実行中の間だけ実行されます";
                    case CHINESE -> "任务只在沙箱运行时运行";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Jobs run only while the genie is awake";
                case GERMAN -> "Aufträge laufen nur, solange der Dschinn wach ist";
                case SPANISH -> "Las tareas solo se ejecutan mientras el genio está despierto";
                case JAPANESE -> "ジョブはジーニーが起きている間だけ実行されます";
                case CHINESE -> "任务只在精灵醒着时运行";
            };
        }

        public String RESUME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Resume";
                case GERMAN -> "Fortsetzen";
                case SPANISH -> "Reanudar";
                case JAPANESE -> "再開";
                case CHINESE -> "恢复";
            };
        }

        public String PAUSE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Pause";
                case GERMAN -> "Pausieren";
                case SPANISH -> "Pausar";
                case JAPANESE -> "一時停止";
                case CHINESE -> "暂停";
            };
        }

        public String LET_THE_JOBS_RUN_AGAIN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Let the jobs run again";
                case GERMAN -> "Die Aufträge wieder laufen lassen";
                case SPANISH -> "Dejar que las tareas vuelvan a ejecutarse";
                case JAPANESE -> "ジョブの実行を再開します";
                case CHINESE -> "让任务重新开始运行";
            };
        }

        public String HOLD_EVERY_JOB_UNTIL_YOU_RESUME_NOTHING_IS_LOST() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Hold every job until you resume; nothing is lost";
                case GERMAN -> "Alle Aufträge zurückhalten, bis du fortsetzt; nichts geht verloren";
                case SPANISH -> "Retener todas las tareas hasta que reanudes; no se pierde nada";
                case JAPANESE -> "再開するまで、すべてのジョブを保留します。何も失われません";
                case CHINESE -> "暂停所有任务，直到你恢复；不会丢失任何内容";
            };
        }

        public String NEW_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New job";
                case GERMAN -> "Neuer Auftrag";
                case SPANISH -> "Nueva tarea";
                case JAPANESE -> "新しいジョブ";
                case CHINESE -> "新建任务";
            };
        }

        public String THE_WEEK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "THE WEEK";
                case GERMAN -> "DIE WOCHE";
                case SPANISH -> "LA SEMANA";
                case JAPANESE -> "この 1 週間";
                case CHINESE -> "本周";
            };
        }

        public String SHOW_ONLY_THE_LAST_RUNS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Show only the last runs";
                case GERMAN -> "Nur die letzten Läufe zeigen";
                case SPANISH -> "Mostrar solo las últimas ejecuciones";
                case JAPANESE -> "最近の実行だけを表示";
                case CHINESE -> "只显示最近的运行";
            };
        }

        public String SHOW_EARLIER_RUNS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Show " + count + " earlier " + (count == 1 ? "run" : "runs");
                case GERMAN -> count + (count == 1 ? " früheren Lauf zeigen" : " frühere Läufe zeigen");
                case SPANISH -> "Mostrar " + count + (count == 1 ? " ejecución anterior" : " ejecuciones anteriores");
                case JAPANESE -> "以前の実行を " + count + " 件表示";
                case CHINESE -> "显示更早的 " + count + " 次运行";
            };
        }

        public String READING_THE_SCHEDULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Reading the schedule…";
                case GERMAN -> "Lese den Zeitplan…";
                case SPANISH -> "Leyendo la programación…";
                case JAPANESE -> "スケジュールを読み込み中…";
                case CHINESE -> "正在读取计划…";
            };
        }

        public String NOTHING_RAN_THIS_WEEK_AND_NOTHING_IS_PLANNED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing ran this week, and nothing is planned.";
                case GERMAN -> "Diese Woche lief nichts, und nichts ist geplant.";
                case SPANISH -> "Esta semana no se ha ejecutado nada, y no hay nada previsto.";
                case JAPANESE -> "今週は何も実行されておらず、予定もありません。";
                case CHINESE -> "本周没有运行过任何任务，也没有任何安排。";
            };
        }

        public String CLICK_AGAIN_TO_SEE_EVERY_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click again to see every job";
                case GERMAN -> "Nochmals klicken, um alle Aufträge zu sehen";
                case SPANISH -> "Haz clic otra vez para ver todas las tareas";
                case JAPANESE -> "もう一度クリックすると、すべてのジョブを表示します";
                case CHINESE -> "再次点击查看所有任务";
            };
        }

        public String CLICK_TO_BRING_THIS_JOBS_TIMES_FORWARD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to bring this job's times forward";
                case GERMAN -> "Klicken, um die Zeiten dieses Auftrags hervorzuheben";
                case SPANISH -> "Haz clic para destacar las horas de esta tarea";
                case JAPANESE -> "クリックすると、このジョブの時刻を強調表示します";
                case CHINESE -> "点击突出显示此任务的时间";
            };
        }

        public String ADDED_BY(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "added by " + genie;
                case GERMAN -> "hinzugefügt von " + genie;
                case SPANISH -> "añadida por " + genie;
                case JAPANESE -> genie + " が追加";
                case CHINESE -> "由 " + genie + " 添加";
            };
        }

        public String OPEN_THE_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Open the conversation";
                case GERMAN -> "Gespräch öffnen";
                case SPANISH -> "Abrir la conversación";
                case JAPANESE -> "会話を開く";
                case CHINESE -> "打开对话";
            };
        }

        public String STOP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stop";
                case GERMAN -> "Anhalten";
                case SPANISH -> "Detener";
                case JAPANESE -> "停止";
                case CHINESE -> "停止";
            };
        }

        public String STOP_THIS_RUN_WHAT_THE_GENIE_DID_SO_FAR_IS_KEPT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop this run; what the sandbox did so far is kept, and saved";
                    case GERMAN -> "Diesen Lauf anhalten; was die Sandbox bis dahin getan hat, bleibt erhalten und wird gesichert";
                    case SPANISH -> "Detener esta ejecución; lo que el sandbox ha hecho hasta ahora se conserva y se guarda";
                    case JAPANESE -> "この実行を止めます。サンドボックスがそこまでに行ったことは残り、保存されます";
                    case CHINESE -> "停止本次运行；沙箱到目前为止所做的都会保留并保存";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Stop this run; what the genie did so far is kept, and saved";
                case GERMAN -> "Diesen Lauf anhalten; was der Dschinn bis dahin getan hat, bleibt erhalten und wird gesichert";
                case SPANISH -> "Detener esta ejecución; lo que el genio ha hecho hasta ahora se conserva y se guarda";
                case JAPANESE -> "この実行を止めます。ジーニーがそこまでに行ったことは残り、保存されます";
                case CHINESE -> "停止本次运行；精灵到目前为止所做的都会保留并保存";
            };
        }

        public String JOBS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count == 0 ? "JOBS" : "JOBS  ·  " + count;
                case GERMAN -> count == 0 ? "AUFTRÄGE" : "AUFTRÄGE  ·  " + count;
                case SPANISH -> count == 0 ? "TAREAS" : "TAREAS  ·  " + count;
                case JAPANESE -> count == 0 ? "ジョブ" : "ジョブ  ·  " + count;
                case CHINESE -> count == 0 ? "任务" : "任务  ·  " + count;
            };
        }

        public String NOTHING_ON_THE_SCHEDULE_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing on the schedule yet";
                case GERMAN -> "Noch nichts im Zeitplan";
                case SPANISH -> "Aún no hay nada programado";
                case JAPANESE -> "スケジュールはまだ空です";
                case CHINESE -> "计划中还没有任务";
            };
        }

        public String GIVE_IT_A_TASK_AND_A_TIME(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Give " + genie + " a task and a time, once or again and again: a morning check of the build, a weekly report, a reminder to tidy up. It works on it in a conversation of its own, and you can read it here afterwards.";
                    case GERMAN -> "Gib " + genie + " eine Aufgabe und eine Zeit, einmalig oder immer wieder: ein morgendlicher Blick auf den Build, ein Wochenbericht, eine Erinnerung zum Aufräumen. Es erledigt sie in einem eigenen Gespräch, das du hinterher hier nachlesen kannst.";
                    case SPANISH -> "Dale a " + genie + " una tarea y una hora, una sola vez o de forma periódica: revisar la compilación cada mañana, un informe semanal, un recordatorio para ordenar. La hace en una conversación propia, que luego puedes leer aquí.";
                    case JAPANESE -> genie + " にタスクと時刻を与えましょう。一度きりでも、繰り返しでも構いません。毎朝のビルド確認、週次レポート、片付けのリマインダーなど。サンドボックスは専用の会話で作業し、その内容はあとでここで読めます。";
                    case CHINESE -> "给 " + genie + " 一项任务和一个时间，可以只做一次，也可以反复执行：每天早上检查构建、每周写一份报告、提醒你整理。它会在单独的对话中完成，之后你可以在这里查看。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Give " + genie + " a task and a time, "
                    + "once or again and again: a morning check of the build, a weekly report, a reminder "
                    + "to tidy up. It works on it in a conversation of its own, and you can read it here afterwards.";
                case GERMAN -> "Gib " + genie + " eine Aufgabe und eine Zeit, einmalig oder immer wieder: ein morgendlicher Blick auf den Build, ein Wochenbericht, eine Erinnerung zum Aufräumen. Er erledigt sie in einem eigenen Gespräch, das du hinterher hier nachlesen kannst.";
                case SPANISH -> "Dale a " + genie + " una tarea y una hora, una sola vez o de forma periódica: revisar la compilación cada mañana, un informe semanal, un recordatorio para ordenar. La hace en una conversación propia, que luego puedes leer aquí.";
                case JAPANESE -> genie + " にタスクと時刻を与えましょう。一度きりでも、繰り返しでも構いません。毎朝のビルド確認、週次レポート、片付けのリマインダーなど。ジーニーは専用の会話で作業し、その内容はあとでここで読めます。";
                case CHINESE -> "给 " + genie + " 一项任务和一个时间，可以只做一次，也可以反复执行：每天早上检查构建、每周写一份报告、提醒你整理。它会在单独的对话中完成，之后你可以在这里查看。";
            };
        }

        public String CHANGE_SWITCH_OFF_OR_REMOVE_THIS_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Change, switch off or remove this job";
                case GERMAN -> "Diesen Auftrag ändern, ausschalten oder entfernen";
                case SPANISH -> "Cambiar, desactivar o quitar esta tarea";
                case JAPANESE -> "このジョブを変更、オフ、または削除します";
                case CHINESE -> "修改、关闭或移除此任务";
            };
        }

        public String UNTIL(String day) {
            return switch (lang.spoken()) {
                case ENGLISH -> "until " + day;
                case GERMAN -> "bis " + day;
                case SPANISH -> "hasta " + day;
                case JAPANESE -> day + "まで";
                case CHINESE -> "截至" + day;
            };
        }

        public String SWITCHED_OFF() {
            return switch (lang.spoken()) {
                case ENGLISH -> "switched off";
                case GERMAN -> "ausgeschaltet";
                case SPANISH -> "desactivada";
                case JAPANESE -> "オフ";
                case CHINESE -> "已关闭";
            };
        }

        public String WILL_NOT_RUN_AGAIN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "will not run again";
                case GERMAN -> "läuft nicht mehr";
                case SPANISH -> "no volverá a ejecutarse";
                case JAPANESE -> "今後は実行されません";
                case CHINESE -> "不会再运行";
            };
        }

        public String DUE_NOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "due now";
                case GERMAN -> "jetzt fällig";
                case SPANISH -> "le toca ahora";
                case JAPANESE -> "実行待ち";
                case CHINESE -> "已到时间";
            };
        }

        public String TODAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "today";
                case GERMAN -> "heute";
                case SPANISH -> "hoy";
                case JAPANESE -> "今日";
                case CHINESE -> "今天";
            };
        }

        public String TOMORROW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "tomorrow";
                case GERMAN -> "morgen";
                case SPANISH -> "mañana";
                case JAPANESE -> "明日";
                case CHINESE -> "明天";
            };
        }

        public String NEXT(String day, String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> "next: " + day + ", " + time;
                case GERMAN -> "nächster Lauf: " + day + ", " + time;
                case SPANISH -> "próxima: " + day + ", " + time;
                case JAPANESE -> "次回：" + day + " " + time;
                case CHINESE -> "下次：" + day + " " + time;
            };
        }

        public String CHANGE_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Change…";
                case GERMAN -> "Ändern…";
                case SPANISH -> "Cambiar…";
                case JAPANESE -> "変更…";
                case CHINESE -> "修改…";
            };
        }

        public String SWITCH_OFF() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Switch off";
                case GERMAN -> "Ausschalten";
                case SPANISH -> "Desactivar";
                case JAPANESE -> "オフにする";
                case CHINESE -> "关闭";
            };
        }

        public String SWITCH_ON() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Switch on";
                case GERMAN -> "Einschalten";
                case SPANISH -> "Activar";
                case JAPANESE -> "オンにする";
                case CHINESE -> "开启";
            };
        }

        public String REMOVE_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove…";
                case GERMAN -> "Entfernen…";
                case SPANISH -> "Quitar…";
                case JAPANESE -> "削除…";
                case CHINESE -> "移除…";
            };
        }

        public String TAKE_IT_OFF_THE_SCHEDULE_WHAT_ITS_RUNS_DID_STAYS_IN_THE_HISTORY(String job) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Take \"" + job + "\" off the schedule? What its runs did stays in the history.";
                case GERMAN -> "„" + job + "“ aus dem Zeitplan nehmen? Was seine Läufe getan haben, bleibt im Verlauf.";
                case SPANISH -> "¿Quitar «" + job + "» de la programación? Lo que hicieron sus ejecuciones se queda en el historial.";
                case JAPANESE -> "「" + job + "」をスケジュールから削除しますか？これまでの実行内容は履歴に残ります。";
                case CHINESE -> "要将“" + job + "”从计划中移除吗？它运行过的内容会保留在历史中。";
            };
        }

        public String REMOVE_A_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove a job";
                case GERMAN -> "Auftrag entfernen";
                case SPANISH -> "Quitar una tarea";
                case JAPANESE -> "ジョブの削除";
                case CHINESE -> "移除任务";
            };
        }

        public String REMOVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Remove";
                case GERMAN -> "Entfernen";
                case SPANISH -> "Quitar";
                case JAPANESE -> "削除";
                case CHINESE -> "移除";
            };
        }

        public String KEEP() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Keep";
                case GERMAN -> "Behalten";
                case SPANISH -> "Conservar";
                case JAPANESE -> "残す";
                case CHINESE -> "保留";
            };
        }

        public String ON_CLICK_TO_SWITCH_IT_OFF_KEEPING_IT_ON_THE_SCHEDULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "On: click to switch it off, keeping it on the schedule";
                case GERMAN -> "An: klicken, um ihn auszuschalten; er bleibt im Zeitplan";
                case SPANISH -> "Activada: haz clic para desactivarla; seguirá en la programación";
                case JAPANESE -> "オン：クリックでオフにします。スケジュールには残ります";
                case CHINESE -> "已开启：点击即可关闭，任务仍保留在计划中";
            };
        }

        public String OFF_CLICK_TO_SWITCH_IT_ON() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Off: click to switch it on";
                case GERMAN -> "Aus: klicken, um ihn einzuschalten";
                case SPANISH -> "Desactivada: haz clic para activarla";
                case JAPANESE -> "オフ：クリックでオンにします";
                case CHINESE -> "已关闭：点击即可开启";
            };
        }

        public String CHANGE_A_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Change a job";
                case GERMAN -> "Auftrag ändern";
                case SPANISH -> "Cambiar una tarea";
                case JAPANESE -> "ジョブの変更";
                case CHINESE -> "修改任务";
            };
        }

        public String A_NEW_JOB_FOR(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A new job for " + genie;
                case GERMAN -> "Ein neuer Auftrag für " + genie;
                case SPANISH -> "Una tarea nueva para " + genie;
                case JAPANESE -> genie + " の新しいジョブ";
                case CHINESE -> "为 " + genie + " 新建任务";
            };
        }

        public String IT_GETS_THE_TASK_AT_THE_TIME_YOU_CHOOSE_IN_A_CONVERSATION_OF_ITS_OWN() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "It gets the task at the time you choose, in a conversation of its own, and while it is running: a job whose time came while it was stopped runs as soon as it starts.";
                    case GERMAN -> "Es bekommt die Aufgabe zur gewählten Zeit, in einem eigenen Gespräch, und solange es läuft: Ein Auftrag, dessen Zeit kam, während es gestoppt war, läuft, sobald es startet.";
                    case SPANISH -> "Recibe la tarea a la hora que elijas, en una conversación propia, y mientras está en marcha: una tarea cuya hora llegó mientras estaba detenido se ejecuta en cuanto se inicia.";
                    case JAPANESE -> "選んだ時刻に、専用の会話でタスクを受け取ります。実行は起動中の間だけで、停止中に時刻になったジョブは、起動するとすぐに実行されます。";
                    case CHINESE -> "它会在你选定的时间、在单独的对话中收到任务，但只在运行时执行：停止期间到点的任务会在它启动后立即运行。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "It gets the task at the time you choose, in a conversation of its own, "
                    + "and while it is awake: a job whose time came while it slept runs as soon as it wakes.";
                case GERMAN -> "Er bekommt die Aufgabe zur gewählten Zeit, in einem eigenen Gespräch, und solange er wach ist: Ein Auftrag, dessen Zeit kam, während er schlief, läuft, sobald er aufwacht.";
                case SPANISH -> "Recibe la tarea a la hora que elijas, en una conversación propia, y mientras está despierto: una tarea cuya hora llegó mientras dormía se ejecuta en cuanto despierta.";
                case JAPANESE -> "選んだ時刻に、専用の会話でタスクを受け取ります。実行は起きている間だけで、眠っている間に時刻になったジョブは、起きたらすぐに実行されます。";
                case CHINESE -> "它会在你选定的时间、在单独的对话中收到任务，但只在醒着时执行：休眠期间到点的任务会在它醒来后立即运行。";
            };
        }

        public String CLOSE_WITHOUT_SAVING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Close without saving";
                case GERMAN -> "Schließen, ohne zu speichern";
                case SPANISH -> "Cerrar sin guardar";
                case JAPANESE -> "保存せずに閉じる";
                case CHINESE -> "关闭且不保存";
            };
        }

        public String CANCEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Cancel";
                case GERMAN -> "Abbrechen";
                case SPANISH -> "Cancelar";
                case JAPANESE -> "キャンセル";
                case CHINESE -> "取消";
            };
        }

        public String SAVING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saving…";
                case GERMAN -> "Speichere…";
                case SPANISH -> "Guardando…";
                case JAPANESE -> "保存中…";
                case CHINESE -> "正在保存…";
            };
        }

        public String SAVE_THE_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save the job";
                case GERMAN -> "Auftrag speichern";
                case SPANISH -> "Guardar la tarea";
                case JAPANESE -> "ジョブを保存";
                case CHINESE -> "保存任务";
            };
        }

        public String ADD_TO_THE_SCHEDULE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Add to the schedule";
                case GERMAN -> "Zum Zeitplan hinzufügen";
                case SPANISH -> "Añadir a la programación";
                case JAPANESE -> "スケジュールに追加";
                case CHINESE -> "添加到计划";
            };
        }

        public String CTRL_AND_RETURN_SAVE_TOO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ctrl and Return save too";
                case GERMAN -> "Strg+Eingabe speichert auch";
                case SPANISH -> "Ctrl+Intro también guarda";
                case JAPANESE -> "Ctrl ＋ Enter でも保存できます";
                case CHINESE -> "也可按 Ctrl + Enter 保存";
            };
        }

        public String THE_TASK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "THE TASK";
                case GERMAN -> "DIE AUFGABE";
                case SPANISH -> "LA TAREA";
                case JAPANESE -> "タスク";
                case CHINESE -> "任务内容";
            };
        }

        public String BRIEF_IT_AS_YOU_WOULD_A_COLLEAGUE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Brief it as you would a colleague: what to do, where things are, and what done looks like. Each run starts a fresh conversation; between runs, the agent keeps notes in ~/.genie/HANDOVER.md.";
                    case GERMAN -> "Erklär es so, wie du es jemandem im Team erklären würdest: was zu tun ist, wo die Dinge liegen und woran man erkennt, dass es fertig ist. Jeder Lauf beginnt ein neues Gespräch; zwischen den Läufen führt der Agent Notizen in ~/.genie/HANDOVER.md.";
                    case SPANISH -> "Explícaselo como a alguien de tu equipo: qué hay que hacer, dónde están las cosas y cómo sabrá que ha terminado. Cada ejecución empieza una conversación nueva; entre una y otra, el agente toma notas en ~/.genie/HANDOVER.md.";
                    case JAPANESE -> "同僚に頼むときのように説明してください。何をするのか、どこに何があるのか、どうなれば完了なのか。実行のたびに新しい会話が始まり、実行と実行の間、エージェントは ~/.genie/HANDOVER.md にメモを残します。";
                    case CHINESE -> "像向同事交代工作一样说明：要做什么、东西在哪里、做到什么程度算完成。每次运行都会开始新的对话；两次运行之间，智能体会在 ~/.genie/HANDOVER.md 中记笔记。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Brief it as you would a colleague: what to do, where things are, and "
                    + "what done looks like. Each run starts a fresh conversation; between runs, the genie "
                    + "keeps notes in ~/.genie/HANDOVER.md.";
                case GERMAN -> "Erklär es so, wie du es jemandem im Team erklären würdest: was zu tun ist, wo die Dinge liegen und woran man erkennt, dass es fertig ist. Jeder Lauf beginnt ein neues Gespräch; zwischen den Läufen führt der Dschinn Notizen in ~/.genie/HANDOVER.md.";
                case SPANISH -> "Explícaselo como a alguien de tu equipo: qué hay que hacer, dónde están las cosas y cómo sabrá que ha terminado. Cada ejecución empieza una conversación nueva; entre una y otra, el genio toma notas en ~/.genie/HANDOVER.md.";
                case JAPANESE -> "同僚に頼むときのように説明してください。何をするのか、どこに何があるのか、どうなれば完了なのか。実行のたびに新しい会話が始まり、実行と実行の間、ジーニーは ~/.genie/HANDOVER.md にメモを残します。";
                case CHINESE -> "像向同事交代工作一样说明：要做什么、东西在哪里、做到什么程度算完成。每次运行都会开始新的对话；两次运行之间，精灵会在 ~/.genie/HANDOVER.md 中记笔记。";
            };
        }

        public String WHEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHEN";
                case GERMAN -> "WANN";
                case SPANISH -> "CUÁNDO";
                case JAPANESE -> "実行のタイミング";
                case CHINESE -> "时间";
            };
        }

        public String ONCE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Once";
                case GERMAN -> "Einmal";
                case SPANISH -> "Una vez";
                case JAPANESE -> "1 回だけ";
                case CHINESE -> "一次";
            };
        }

        public String AGAIN_AND_AGAIN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Again and again";
                case GERMAN -> "Immer wieder";
                case SPANISH -> "Periódicamente";
                case JAPANESE -> "繰り返し";
                case CHINESE -> "重复";
            };
        }

        public String IN_AN_HOUR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "In an hour";
                case GERMAN -> "In einer Stunde";
                case SPANISH -> "Dentro de una hora";
                case JAPANESE -> "1 時間後";
                case CHINESE -> "一小时后";
            };
        }

        public String THIS_EVENING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "This evening";
                case GERMAN -> "Heute Abend";
                case SPANISH -> "Esta tarde";
                case JAPANESE -> "今晩";
                case CHINESE -> "今晚";
            };
        }

        public String TOMORROW_MORNING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Tomorrow morning";
                case GERMAN -> "Morgen früh";
                case SPANISH -> "Mañana por la mañana";
                case JAPANESE -> "明日の朝";
                case CHINESE -> "明天早上";
            };
        }

        public String MONDAY_MORNING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Monday morning";
                case GERMAN -> "Montagmorgen";
                case SPANISH -> "El lunes por la mañana";
                case JAPANESE -> "月曜の朝";
                case CHINESE -> "周一早上";
            };
        }

        public String AT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "At";
                case GERMAN -> "Um";
                case SPANISH -> "A las";
                case JAPANESE -> "時刻";
                case CHINESE -> "时间";
            };
        }

        public String A_NUMBER_FROM_0_TO_59() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A number from 0 to 59";
                case GERMAN -> "Eine Zahl von 0 bis 59";
                case SPANISH -> "Un número del 0 al 59";
                case JAPANESE -> "0〜59 の数";
                case CHINESE -> "0 到 59 之间的数字";
            };
        }

        public String MINUTES_PAST_EACH_HOUR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "minutes past each hour";
                case GERMAN -> "Minuten nach jeder vollen Stunde";
                case SPANISH -> "minutos después de cada hora en punto";
                case JAPANESE -> "分（毎時）";
                case CHINESE -> "分（每小时）";
            };
        }

        public String FIVE_FIELDS_AS_CRON_HAS_THEM() {
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Five fields, as cron has them: minute, hour, day of the month, month, "
                    + "day of the week. 0 9 1 * * is nine on the first of each month; */30 * * * * every half hour.";
                case GERMAN -> "Fünf Felder, wie bei cron: Minute, Stunde, Tag des Monats, Monat, Wochentag. 0 9 1 * * ist neun Uhr am Ersten jedes Monats; */30 * * * * jede halbe Stunde.";
                case SPANISH -> "Cinco campos, como en cron: minuto, hora, día del mes, mes y día de la semana. 0 9 1 * * son las nueve del día 1 de cada mes; */30 * * * *, cada media hora.";
                case JAPANESE -> "cron と同じ 5 つのフィールド：分、時、日、月、曜日。0 9 1 * * は毎月 1 日の 9 時、*/30 * * * * は 30 分ごとです。";
                case CHINESE -> "与 cron 相同的五个字段：分、时、日、月、星期。0 9 1 * * 表示每月 1 日 9 点；*/30 * * * * 表示每半小时一次。";
            };
        }

        public String SUCH_AS_09_00_OR_9_30() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Such as 09:00, or 9.30";
                case GERMAN -> "Etwa 09:00 oder 9.30";
                case SPANISH -> "Como 09:00, o 9.30";
                case JAPANESE -> "例：09:00、9.30";
                case CHINESE -> "例如 09:00 或 9.30";
            };
        }

        public String ENDS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ends";
                case GERMAN -> "Endet";
                case SPANISH -> "Termina";
                case JAPANESE -> "終了";
                case CHINESE -> "结束";
            };
        }

        public String NEVER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Never";
                case GERMAN -> "Nie";
                case SPANISH -> "Nunca";
                case JAPANESE -> "なし";
                case CHINESE -> "从不";
            };
        }

        public String ON_A_DAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "On a day";
                case GERMAN -> "An einem Tag";
                case SPANISH -> "Un día concreto";
                case JAPANESE -> "指定日";
                case CHINESE -> "指定日期";
            };
        }

        public String THE_MONTH_BEFORE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The month before";
                case GERMAN -> "Voriger Monat";
                case SPANISH -> "Mes anterior";
                case JAPANESE -> "前の月";
                case CHINESE -> "上个月";
            };
        }

        public String THE_MONTH_AFTER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The month after";
                case GERMAN -> "Nächster Monat";
                case SPANISH -> "Mes siguiente";
                case JAPANESE -> "次の月";
                case CHINESE -> "下个月";
            };
        }

        public String MONTH_AND_YEAR(YearMonth month) {
            return switch (lang.spoken()) {
                case ENGLISH -> month.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + month.getYear();
                case GERMAN -> month.getMonth().getDisplayName(TextStyle.FULL_STANDALONE, Locale.GERMAN) + " " + month.getYear();
                case SPANISH -> month.getMonth().getDisplayName(TextStyle.FULL_STANDALONE, Locale.of("es")) + " de " + month.getYear();
                case JAPANESE -> month.getYear() + "年" + month.getMonthValue() + "月";
                case CHINESE -> month.getYear() + "年" + month.getMonthValue() + "月";
            };
        }

        public String WEEKDAY_IN_TWO_LETTERS(DayOfWeek day) {
            return switch (lang.spoken()) {
                case ENGLISH -> day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).substring(0, 2);
                case GERMAN -> day.getDisplayName(TextStyle.SHORT, Locale.GERMAN).substring(0, 2);
                case SPANISH -> day.getDisplayName(TextStyle.SHORT, Locale.of("es")).substring(0, 2);
                case JAPANESE -> day.getDisplayName(TextStyle.SHORT, Locale.JAPANESE);
                case CHINESE -> day.getDisplayName(TextStyle.SHORT, Locale.CHINESE);
            };
        }

        public String WEEKDAY(DayOfWeek day) {
            return switch (lang.spoken()) {
                case ENGLISH -> day.getDisplayName(TextStyle.FULL, Locale.ENGLISH);
                case GERMAN -> day.getDisplayName(TextStyle.FULL, Locale.GERMAN);
                case SPANISH -> day.getDisplayName(TextStyle.FULL, Locale.of("es"));
                case JAPANESE -> day.getDisplayName(TextStyle.FULL, Locale.JAPANESE);
                case CHINESE -> day.getDisplayName(TextStyle.FULL, Locale.CHINESE);
            };
        }

        public String DAYS_LISTED(List<String> names) {
            return switch (lang.spoken()) {
                case ENGLISH -> listedInEnglish(names);
                case GERMAN -> listedInGerman(names);
                case SPANISH -> listedInSpanish(names);
                case JAPANESE -> listedInJapanese(names);
                case CHINESE -> listedInChinese(names);
            };
        }

        public String EVERY_HOUR_ON_THE_HOUR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every hour, on the hour";
                case GERMAN -> "Jede volle Stunde";
                case SPANISH -> "Cada hora en punto";
                case JAPANESE -> "毎時 0 分";
                case CHINESE -> "每小时整点";
            };
        }

        public String EVERY_HOUR_AT_PAST(String minute) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every hour at " + minute + " past";
                case GERMAN -> "Stündlich, " + minute + " Minuten nach der vollen Stunde";
                case SPANISH -> "Cada hora, a los " + minute + " minutos";
                case JAPANESE -> "毎時 " + minute + " 分";
                case CHINESE -> "每小时的第 " + minute + " 分钟";
            };
        }

        public String EVERY_DAY_AT(String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every day at " + time;
                case GERMAN -> "Täglich um " + time;
                case SPANISH -> "Todos los días a " + hourInSpanish(time);
                case JAPANESE -> "毎日 " + time;
                case CHINESE -> "每天 " + time;
            };
        }

        public String EVERY_WEEKDAY_AT(String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every weekday at " + time;
                case GERMAN -> "Montags bis freitags um " + time;
                case SPANISH -> "De lunes a viernes a " + hourInSpanish(time);
                case JAPANESE -> "平日の " + time;
                case CHINESE -> "工作日 " + time;
            };
        }

        public String EVERY_DAYS_AT(String days, String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every " + days + " at " + time;
                case GERMAN -> "Jeden " + days + " um " + time;
                case SPANISH -> "Cada " + days + " a " + hourInSpanish(time);
                case JAPANESE -> "毎週" + days + "の " + time;
                case CHINESE -> "每" + days + " " + time;
            };
        }

        public String EVERY_MINUTES(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every " + count + " minutes";
                case GERMAN -> "Alle " + count + " Minuten";
                case SPANISH -> "Cada " + count + " minutos";
                case JAPANESE -> count + " 分ごと";
                case CHINESE -> "每 " + count + " 分钟";
            };
        }

        public String EVERY_HOURS_ON_THE_HOUR(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every " + count + " hours, on the hour";
                case GERMAN -> "Alle " + count + " Stunden, zur vollen Stunde";
                case SPANISH -> "Cada " + count + " horas, en punto";
                case JAPANESE -> count + " 時間ごと（0 分）";
                case CHINESE -> "每 " + count + " 小时（整点）";
            };
        }

        public String EVERY_HOURS_AT_PAST(int count, String minute) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every " + count + " hours, at " + minute + " past";
                case GERMAN -> "Alle " + count + " Stunden, " + minute + " Minuten nach der vollen Stunde";
                case SPANISH -> "Cada " + count + " horas, a los " + minute + " minutos";
                case JAPANESE -> count + " 時間ごと（" + minute + " 分）";
                case CHINESE -> "每 " + count + " 小时（第 " + minute + " 分钟）";
            };
        }

        public String ON_THE_CRON_SCHEDULE(String cron) {
            return switch (lang.spoken()) {
                case ENGLISH -> "On the cron schedule “" + cron + "”";
                case GERMAN -> "Nach dem cron-Ausdruck „" + cron + "“";
                case SPANISH -> "Según la expresión cron «" + cron + "»";
                case JAPANESE -> "cron 式「" + cron + "」のとおり";
                case CHINESE -> "按 cron 表达式“" + cron + "”";
            };
        }

        public String EVERY_HOUR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every hour";
                case GERMAN -> "Stündlich";
                case SPANISH -> "Cada hora";
                case JAPANESE -> "毎時";
                case CHINESE -> "每小时";
            };
        }

        public String EVERY_DAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Every day";
                case GERMAN -> "Täglich";
                case SPANISH -> "Cada día";
                case JAPANESE -> "毎日";
                case CHINESE -> "每天";
            };
        }

        public String WEEKDAYS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Weekdays";
                case GERMAN -> "Mo bis Fr";
                case SPANISH -> "De lunes a viernes";
                case JAPANESE -> "平日";
                case CHINESE -> "工作日";
            };
        }

        public String SOME_DAYS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Some days";
                case GERMAN -> "Bestimmte Tage";
                case SPANISH -> "Algunos días";
                case JAPANESE -> "曜日を指定";
                case CHINESE -> "指定星期";
            };
        }

        public String CUSTOM() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Custom";
                case GERMAN -> "Eigener Ausdruck";
                case SPANISH -> "Personalizado";
                case JAPANESE -> "カスタム";
                case CHINESE -> "自定义";
            };
        }

        public String WRITE_WHAT_THE_GENIE_SHOULD_DO() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Write what the agent should do.";
                    case GERMAN -> "Schreib, was der Agent tun soll.";
                    case SPANISH -> "Escribe lo que debe hacer el agente.";
                    case JAPANESE -> "エージェントにしてほしいことを書いてください。";
                    case CHINESE -> "请写下智能体要做的事。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Write what the genie should do.";
                case GERMAN -> "Schreib, was der Dschinn tun soll.";
                case SPANISH -> "Escribe lo que debe hacer el genio.";
                case JAPANESE -> "ジーニーにしてほしいことを書いてください。";
                case CHINESE -> "请写下精灵要做的事。";
            };
        }

        public String A_TASK_CAN_BE_AT_MOST(int most, int has) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A task can be at most " + String.format("%,d", most) + " characters; this one has " + String.format("%,d", has) + ".";
                case GERMAN -> "Eine Aufgabe darf höchstens " + String.format(Locale.GERMAN, "%,d", most) + " Zeichen lang sein; diese hat " + String.format(Locale.GERMAN, "%,d", has) + ".";
                case SPANISH -> "Una tarea puede tener como mucho " + String.format(Locale.of("es"), "%,d", most) + " caracteres; esta tiene " + String.format(Locale.of("es"), "%,d", has) + ".";
                case JAPANESE -> "タスクは最大 " + String.format("%,d", most) + " 文字までです。いまは " + String.format("%,d", has) + " 文字あります。";
                case CHINESE -> "任务最多 " + String.format("%,d", most) + " 个字符，当前有 " + String.format("%,d", has) + " 个。";
            };
        }

        public String THAT_TIME_HAS_PASSED_PICK_A_LATER_ONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "That time has passed. Pick a later one.";
                case GERMAN -> "Diese Zeit ist schon vorbei. Wähle eine spätere.";
                case SPANISH -> "Esa hora ya ha pasado. Elige una más tarde.";
                case JAPANESE -> "その時刻はもう過ぎています。もっと後の時刻を選んでください。";
                case CHINESE -> "这个时间已经过去了，请选择更晚的时间。";
            };
        }

        public String THE_MINUTE_PAST_THE_HOUR_IS_A_NUMBER_FROM_0_TO_59() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The minute past the hour is a number from 0 to 59.";
                case GERMAN -> "Die Minute nach der vollen Stunde ist eine Zahl von 0 bis 59.";
                case SPANISH -> "El minuto de cada hora es un número del 0 al 59.";
                case JAPANESE -> "分は 0〜59 の数で指定してください。";
                case CHINESE -> "分钟数应为 0 到 59 之间的数字。";
            };
        }

        public String PICK_AT_LEAST_ONE_DAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Pick at least one day.";
                case GERMAN -> "Wähle mindestens einen Tag.";
                case SPANISH -> "Elige al menos un día.";
                case JAPANESE -> "曜日を 1 つ以上選んでください。";
                case CHINESE -> "请至少选择一天。";
            };
        }

        public String WRITE_A_CRON_EXPRESSION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Write a cron expression, such as 0 9 * * 1-5.";
                case GERMAN -> "Schreib einen cron-Ausdruck, etwa 0 9 * * 1-5.";
                case SPANISH -> "Escribe una expresión cron, como 0 9 * * 1-5.";
                case JAPANESE -> "cron 式を書いてください。例：0 9 * * 1-5";
                case CHINESE -> "请填写 cron 表达式，例如 0 9 * * 1-5。";
            };
        }

        public String THE_LAST_DAY_HAS_PASSED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The last day has passed.";
                case GERMAN -> "Der letzte Tag ist schon vorbei.";
                case SPANISH -> "El último día ya ha pasado.";
                case JAPANESE -> "最終日はもう過ぎています。";
                case CHINESE -> "最后一天已经过去了。";
            };
        }

        public String WRITE_THE_TIME_AS_HOURS_AND_MINUTES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Write the time as hours and minutes, such as 09:00.";
                case GERMAN -> "Gib die Zeit in Stunden und Minuten an, etwa 09:00.";
                case SPANISH -> "Escribe la hora con horas y minutos, como 09:00.";
                case JAPANESE -> "時刻は時と分で書いてください。例：09:00";
                case CHINESE -> "请按小时和分钟填写时间，例如 09:00。";
            };
        }

        public String ONCE_AT_FROM_NOW(String day, String time, String fromNow) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Once, " + day + " at " + time + " — " + fromNow + ".";
                case GERMAN -> "Einmal, " + day + " um " + time + " – " + fromNow + ".";
                case SPANISH -> "Una vez, " + day + " a " + hourInSpanish(time) + " — " + fromNow + ".";
                case JAPANESE -> "1 回だけ、" + day + " " + time + "（" + fromNow + "）。";
                case CHINESE -> "仅一次，" + day + " " + time + "（" + fromNow + "）。";
            };
        }

        public String FIRST_AT(String day, String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> "first " + day + " at " + time;
                case GERMAN -> "zuerst " + day + " um " + time;
                case SPANISH -> "la primera, " + day + " a " + hourInSpanish(time);
                case JAPANESE -> "初回は" + day + " " + time;
                case CHINESE -> "首次为" + day + " " + time;
            };
        }

        public String BUT_NOT_BEFORE_ITS_LAST_DAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "but not before its last day";
                case GERMAN -> "aber kein Lauf mehr vor seinem letzten Tag";
                case SPANISH -> "pero ninguna antes de su último día";
                case JAPANESE -> "ただし、最終日までに実行される回はありません";
                case CHINESE -> "但在结束日期之前不会运行";
            };
        }

        public String OILLAMP_READS_THE_EXPRESSION_WHEN_YOU_SAVE_THE_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp reads the expression when you save the job.";
                case GERMAN -> "oillamp liest den Ausdruck, wenn du den Auftrag speicherst.";
                case SPANISH -> "oillamp lee la expresión cuando guardas la tarea.";
                case JAPANESE -> "式は、ジョブを保存するときに oillamp が読み取ります。";
                case CHINESE -> "保存任务时，oillamp 会读取该表达式。";
            };
        }

        public String ONCE_AT(String day, String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Once, " + day + " at " + time;
                case GERMAN -> "Einmal, " + day + " um " + time;
                case SPANISH -> "Una vez, " + day + " a " + hourInSpanish(time);
                case JAPANESE -> "1 回だけ、" + day + " " + time;
                case CHINESE -> "仅一次，" + day + " " + time;
            };
        }

        public String ONCE_WITHOUT_A_TIME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Once";
                case GERMAN -> "Einmal";
                case SPANISH -> "Una vez";
                case JAPANESE -> "1 回だけ";
                case CHINESE -> "仅一次";
            };
        }

        public String A_JOB_THAT_HAS_RUN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A job that has run";
                case GERMAN -> "Ein gelaufener Auftrag";
                case SPANISH -> "Una tarea ya ejecutada";
                case JAPANESE -> "実行済みのジョブ";
                case CHINESE -> "已运行的任务";
            };
        }

        public String A_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A job";
                case GERMAN -> "Ein Auftrag";
                case SPANISH -> "Una tarea";
                case JAPANESE -> "ジョブ";
                case CHINESE -> "任务";
            };
        }

        public String WORKING_ON_IT_SINCE(String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> "working on it, since " + time;
                case GERMAN -> "arbeitet daran, seit " + time;
                case SPANISH -> "trabajando en ello desde " + hourInSpanish(time);
                case JAPANESE -> time + " から作業中";
                case CHINESE -> "自 " + time + " 起处理中";
            };
        }

        public String NOW_ON_THE_TIMELINE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Now";
                case GERMAN -> "Jetzt";
                case SPANISH -> "Ahora";
                case JAPANESE -> "現在";
                case CHINESE -> "现在";
            };
        }

        public String ITS_TIME_CAME_IT_RUNS_AS_SOON_AS_THE_GENIE_IS_AWAKE_AND_FREE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "its time came; it runs as soon as the sandbox is running and free";
                    case GERMAN -> "seine Zeit ist gekommen; er läuft, sobald die Sandbox läuft und frei ist";
                    case SPANISH -> "le ha llegado la hora; se ejecuta en cuanto el sandbox esté en marcha y libre";
                    case JAPANESE -> "時刻になりました。サンドボックスが実行中で手が空きしだい実行されます";
                    case CHINESE -> "时间已到；沙箱运行且空闲时就会运行";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "its time came; it runs as soon as the genie is awake and free";
                case GERMAN -> "seine Zeit ist gekommen; er läuft, sobald der Dschinn wach und frei ist";
                case SPANISH -> "le ha llegado la hora; se ejecuta en cuanto el genio esté despierto y libre";
                case JAPANESE -> "時刻になりました。ジーニーが起きて手が空きしだい実行されます";
                case CHINESE -> "时间已到；精灵醒着且空闲时就会运行";
            };
        }

        public String TIMES_FROM_TO(int times, String first, String last) {
            return switch (lang.spoken()) {
                case ENGLISH -> times + " times, " + first + " to " + last;
                case GERMAN -> times + "-mal, " + first + " bis " + last;
                case SPANISH -> times + " veces, de " + first + " a " + last;
                case JAPANESE -> times + " 回、" + first + "〜" + last;
                case CHINESE -> times + " 次，" + first + " 至 " + last;
            };
        }

        public String DONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Done";
                case GERMAN -> "Erledigt";
                case SPANISH -> "Hecha";
                case JAPANESE -> "完了";
                case CHINESE -> "完成";
            };
        }

        public String FAILED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Failed";
                case GERMAN -> "Fehlgeschlagen";
                case SPANISH -> "Falló";
                case JAPANESE -> "失敗";
                case CHINESE -> "失败";
            };
        }

        public String RAN_OUT_OF_TIME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ran out of time";
                case GERMAN -> "Zeit abgelaufen";
                case SPANISH -> "Se quedó sin tiempo";
                case JAPANESE -> "時間切れ";
                case CHINESE -> "超时";
            };
        }

        public String STOPPED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stopped";
                case GERMAN -> "Angehalten";
                case SPANISH -> "Detenida";
                case JAPANESE -> "停止済み";
                case CHINESE -> "已停止";
            };
        }
    }

    /// The words of a genie's History page: the moments its home was saved at, its branches, and
    /// going back to a moment.
    public record HistoryPage(Lang lang) {
        public String THE_HISTORY_COULD_NOT_BE_READ(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The history could not be read: " + reason;
                case GERMAN -> "Der Verlauf ließ sich nicht lesen: " + reason;
                case SPANISH -> "No se pudo leer el historial: " + reason;
                case JAPANESE -> "履歴を読み込めませんでした：" + reason;
                case CHINESE -> "无法读取历史记录：" + reason;
            };
        }

        public String THE_HISTORYS_SETTINGS_COULD_NOT_BE_READ(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "The history's settings could not be read: " + reason;
                case GERMAN -> "Die Einstellungen des Verlaufs ließen sich nicht lesen: " + reason;
                case SPANISH -> "No se pudieron leer los ajustes del historial: " + reason;
                case JAPANESE -> "履歴の設定を読み込めませんでした：" + reason;
                case CHINESE -> "无法读取历史记录的设置：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_CHANGE_WHEN_IT_SAVES(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not change when it saves: " + reason;
                case GERMAN -> "oillamp konnte nicht ändern, wann gespeichert wird: " + reason;
                case SPANISH -> "oillamp no pudo cambiar cuándo guarda: " + reason;
                case JAPANESE -> "oillamp は保存のタイミングを変更できませんでした：" + reason;
                case CHINESE -> "oillamp 无法更改保存时机：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_CHANGE_HOW_FAR_THE_HISTORY_MAY_GROW(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not change how far the history may grow: " + reason;
                case GERMAN -> "oillamp konnte nicht ändern, wie weit der Verlauf wachsen darf: " + reason;
                case SPANISH -> "oillamp no pudo cambiar cuánto puede crecer el historial: " + reason;
                case JAPANESE -> "oillamp は履歴の上限サイズを変更できませんでした：" + reason;
                case CHINESE -> "oillamp 无法更改历史记录可增长的大小：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_SAVE(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not save: " + reason;
                case GERMAN -> "oillamp konnte nicht speichern: " + reason;
                case SPANISH -> "oillamp no pudo guardar: " + reason;
                case JAPANESE -> "oillamp は保存できませんでした：" + reason;
                case CHINESE -> "oillamp 无法保存：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_START_THE_BRANCH(String branch, String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not start the branch " + branch + ": " + reason;
                case GERMAN -> "oillamp konnte den Zweig " + branch + " nicht anlegen: " + reason;
                case SPANISH -> "oillamp no pudo crear la rama " + branch + ": " + reason;
                case JAPANESE -> "oillamp はブランチ " + branch + " を作成できませんでした：" + reason;
                case CHINESE -> "oillamp 无法创建分支 " + branch + "：" + reason;
            };
        }

        public String OILLAMP_REFUSED_DELETING_THE_BRANCH(String branch, String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp refused deleting the branch " + branch + ": " + reason;
                case GERMAN -> "oillamp verweigerte das Löschen des Zweigs " + branch + ": " + reason;
                case SPANISH -> "oillamp se negó a eliminar la rama " + branch + ": " + reason;
                case JAPANESE -> "oillamp はブランチ " + branch + " の削除を拒否しました：" + reason;
                case CHINESE -> "oillamp 拒绝删除分支 " + branch + "：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_DELETE_THE_BRANCH(String branch, String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not delete the branch " + branch + ": " + reason;
                case GERMAN -> "oillamp konnte den Zweig " + branch + " nicht löschen: " + reason;
                case SPANISH -> "oillamp no pudo eliminar la rama " + branch + ": " + reason;
                case JAPANESE -> "oillamp はブランチ " + branch + " を削除できませんでした：" + reason;
                case CHINESE -> "oillamp 无法删除分支 " + branch + "：" + reason;
            };
        }

        public String OILLAMP_REFUSED_RESETTING(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp refused resetting: " + reason;
                case GERMAN -> "oillamp verweigerte das Zurücksetzen: " + reason;
                case SPANISH -> "oillamp se negó a restablecer: " + reason;
                case JAPANESE -> "oillamp はリセットを拒否しました：" + reason;
                case CHINESE -> "oillamp 拒绝重置：" + reason;
            };
        }

        public String OILLAMP_REFUSED_TIDYING_UP(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp refused tidying up: " + reason;
                case GERMAN -> "oillamp verweigerte das Aufräumen: " + reason;
                case SPANISH -> "oillamp se negó a ordenar: " + reason;
                case JAPANESE -> "oillamp は整理を拒否しました：" + reason;
                case CHINESE -> "oillamp 拒绝整理：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_DELETE_OLD_MOMENTS(String reason) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "oillamp could not delete old snapshots: " + reason;
                    case GERMAN -> "oillamp konnte alte Snapshots nicht löschen: " + reason;
                    case SPANISH -> "oillamp no pudo eliminar instantáneas antiguas: " + reason;
                    case JAPANESE -> "oillamp は古いスナップショットを削除できませんでした：" + reason;
                    case CHINESE -> "oillamp 无法删除旧的快照：" + reason;
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not delete old moments: " + reason;
                case GERMAN -> "oillamp konnte alte Stände nicht löschen: " + reason;
                case SPANISH -> "oillamp no pudo eliminar momentos antiguos: " + reason;
                case JAPANESE -> "oillamp は古い時点を削除できませんでした：" + reason;
                case CHINESE -> "oillamp 无法删除旧的保存点：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_GO_BACK(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not go back: " + reason;
                case GERMAN -> "oillamp konnte nicht zurückgehen: " + reason;
                case SPANISH -> "oillamp no pudo volver atrás: " + reason;
                case JAPANESE -> "oillamp は戻せませんでした：" + reason;
                case CHINESE -> "oillamp 无法回退：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_MOVE_TO(String branch, String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not move to " + branch + ": " + reason;
                case GERMAN -> "oillamp konnte nicht zu " + branch + " wechseln: " + reason;
                case SPANISH -> "oillamp no pudo pasar a " + branch + ": " + reason;
                case JAPANESE -> "oillamp は " + branch + " に移動できませんでした：" + reason;
                case CHINESE -> "oillamp 无法切换到 " + branch + "：" + reason;
            };
        }

        public String OILLAMP_COULD_NOT_RESET(String reason) {
            return switch (lang.spoken()) {
                case ENGLISH -> "oillamp could not reset: " + reason;
                case GERMAN -> "oillamp konnte nicht zurücksetzen: " + reason;
                case SPANISH -> "oillamp no pudo restablecer: " + reason;
                case JAPANESE -> "oillamp はリセットできませんでした：" + reason;
                case CHINESE -> "oillamp 无法重置：" + reason;
            };
        }

        public String NOTHING_CHANGED_SINCE_THE_NEWEST_MOMENT_SO_IT_HOLDS_HOW_THE_GENIE_IS_NOW() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Nothing changed since the newest snapshot, so it already holds the sandbox as it is now.";
                    case GERMAN -> "Seit dem neuesten Snapshot hat sich nichts geändert, er hält also schon die Sandbox fest, wie sie jetzt ist.";
                    case SPANISH -> "Nada cambió desde la instantánea más reciente, así que ya guarda el sandbox tal como está ahora.";
                    case JAPANESE -> "最新のスナップショットから何も変わっていないので、そのスナップショットがすでに現在のサンドボックスの状態です。";
                    case CHINESE -> "自最新的快照以来没有任何变化，它已经保存了沙箱现在的状态。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing changed since the newest moment, so it holds how the genie is now already.";
                case GERMAN -> "Seit dem neuesten Stand hat sich nichts geändert, er hält also schon fest, wie der Dschinn jetzt ist.";
                case SPANISH -> "Nada cambió desde el momento más reciente, así que ya guarda cómo está el genio ahora.";
                case JAPANESE -> "最新の時点から何も変わっていないので、その時点がすでに今のジーニーの状態です。";
                case CHINESE -> "自最新的保存点以来没有任何变化，它已经保存了精灵现在的状态。";
            };
        }

        public String THE_HISTORY_FITS_WITHIN_ITS_SIZE_SO_THERE_IS_NOTHING_TO_DELETE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "The history fits within its size, so there is nothing to delete.";
                case GERMAN -> "Der Verlauf passt in seine Größe, es gibt also nichts zu löschen.";
                case SPANISH -> "El historial cabe en su tamaño, así que no hay nada que eliminar.";
                case JAPANESE -> "履歴はサイズ内に収まっているので、削除するものはありません。";
                case CHINESE -> "历史记录没有超出大小，因此没有需要删除的内容。";
            };
        }

        public String SAVING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saving…";
                case GERMAN -> "Speichere…";
                case SPANISH -> "Guardando…";
                case JAPANESE -> "保存中…";
                case CHINESE -> "正在保存…";
            };
        }

        public String STARTING_THE_BRANCH(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Starting the branch " + branch + "…";
                case GERMAN -> "Lege den Zweig " + branch + " an…";
                case SPANISH -> "Creando la rama " + branch + "…";
                case JAPANESE -> "ブランチ " + branch + " を作成中…";
                case CHINESE -> "正在创建分支 " + branch + "…";
            };
        }

        public String LOOKING_AT_WHAT_THE_BRANCH_HOLDS(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Looking at what the branch " + branch + " holds…";
                case GERMAN -> "Sehe nach, was der Zweig " + branch + " enthält…";
                case SPANISH -> "Mirando qué contiene la rama " + branch + "…";
                case JAPANESE -> "ブランチ " + branch + " の中身を確認中…";
                case CHINESE -> "正在查看分支 " + branch + " 包含的内容…";
            };
        }

        public String DELETING_THE_BRANCH(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Deleting the branch " + branch + "…";
                case GERMAN -> "Lösche den Zweig " + branch + "…";
                case SPANISH -> "Eliminando la rama " + branch + "…";
                case JAPANESE -> "ブランチ " + branch + " を削除中…";
                case CHINESE -> "正在删除分支 " + branch + "…";
            };
        }

        public String LOOKING_AT_WHAT_A_RESET_WOULD_THROW_AWAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Looking at what a reset would throw away…";
                case GERMAN -> "Sehe nach, was ein Zurücksetzen verwerfen würde…";
                case SPANISH -> "Mirando qué se perdería al restablecer…";
                case JAPANESE -> "リセットで失われるものを確認中…";
                case CHINESE -> "正在查看重置会丢弃哪些内容…";
            };
        }

        public String LOOKING_AT_WHAT_DOES_NOT_FIT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Looking at what does not fit…";
                case GERMAN -> "Sehe nach, was nicht mehr hineinpasst…";
                case SPANISH -> "Mirando qué no cabe…";
                case JAPANESE -> "収まらないものを確認中…";
                case CHINESE -> "正在查看哪些内容超出了大小…";
            };
        }

        public String DELETING_OLD_MOMENTS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Deleting old snapshots…";
                    case GERMAN -> "Lösche alte Snapshots…";
                    case SPANISH -> "Eliminando instantáneas antiguas…";
                    case JAPANESE -> "古いスナップショットを削除中…";
                    case CHINESE -> "正在删除旧的快照…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Deleting old moments…";
                case GERMAN -> "Lösche alte Stände…";
                case SPANISH -> "Eliminando momentos antiguos…";
                case JAPANESE -> "古い時点を削除中…";
                case CHINESE -> "正在删除旧的保存点…";
            };
        }

        public String GOING_BACK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Going back…";
                case GERMAN -> "Gehe zurück…";
                case SPANISH -> "Volviendo atrás…";
                case JAPANESE -> "戻しています…";
                case CHINESE -> "正在回退…";
            };
        }

        public String MOVING_TO(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Moving to " + branch + "…";
                case GERMAN -> "Wechsle zu " + branch + "…";
                case SPANISH -> "Pasando a " + branch + "…";
                case JAPANESE -> branch + " に移動中…";
                case CHINESE -> "正在切换到 " + branch + "…";
            };
        }

        public String RESETTING() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Resetting…";
                case GERMAN -> "Setze zurück…";
                case SPANISH -> "Restableciendo…";
                case JAPANESE -> "リセット中…";
                case CHINESE -> "正在重置…";
            };
        }

        public String IS_WAKING_GO_BACK_ONCE_IT_IS_AWAKE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is starting; go back once it is running";
                    case GERMAN -> genie + " startet; geh zurück, sobald es läuft";
                    case SPANISH -> genie + " se está iniciando; vuelve atrás cuando esté en marcha";
                    case JAPANESE -> genie + " を起動しています。実行中になってから戻ってください";
                    case CHINESE -> genie + " 正在启动；请等它运行后再回退";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is waking; go back once it is awake";
                case GERMAN -> genie + " wacht auf; geh zurück, sobald er wach ist";
                case SPANISH -> genie + " se está despertando; vuelve atrás cuando esté despierto";
                case JAPANESE -> genie + " が起きようとしています。起きてから戻ってください";
                case CHINESE -> genie + " 正在醒来；请等它醒来后再回退";
            };
        }

        public String IS_FALLING_ASLEEP_GO_BACK_ONCE_IT_IS_ASLEEP(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is stopping; go back once it is stopped";
                    case GERMAN -> genie + " wird gestoppt; geh zurück, sobald es gestoppt ist";
                    case SPANISH -> genie + " se está deteniendo; vuelve atrás cuando esté detenido";
                    case JAPANESE -> genie + " を停止しています。停止してから戻ってください";
                    case CHINESE -> genie + " 正在停止；请等它停止后再回退";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is going to sleep; go back once it is asleep";
                case GERMAN -> genie + " schläft ein; geh zurück, sobald er schläft";
                case SPANISH -> genie + " se está durmiendo; vuelve atrás cuando esté dormido";
                case JAPANESE -> genie + " が眠ろうとしています。眠ってから戻ってください";
                case CHINESE -> genie + " 正在入睡；请等它睡着后再回退";
            };
        }

        public String IS_WORKING_GO_BACK_ONCE_IT_IS_DONE(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is working; go back once it is done";
                case GERMAN -> genie + " arbeitet; geh zurück, sobald er fertig ist";
                case SPANISH -> genie + " está trabajando; vuelve atrás cuando termine";
                case JAPANESE -> genie + " は作業中です。終わってから戻ってください";
                case CHINESE -> genie + " 正在工作；请等它完成后再回退";
            };
        }

        public String A_JOB_IS_RUNNING_GO_BACK_ONCE_IT_IS_DONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A job is running; go back once it is done";
                case GERMAN -> "Ein Auftrag läuft; geh zurück, sobald er fertig ist";
                case SPANISH -> "Hay una tarea en curso; vuelve atrás cuando termine";
                case JAPANESE -> "ジョブを実行中です。終わってから戻ってください";
                case CHINESE -> "有任务正在运行；请等它完成后再回退";
            };
        }

        public String SEND_IT_TO_SLEEP_FIRST_ITS_HOME_CHANGES_ONLY_WHILE_IT_SLEEPS(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop " + genie + " first: its home directory changes only while it is stopped.";
                    case GERMAN -> "Stoppe " + genie + " zuerst: Das Home-Verzeichnis von " + genie + " ändert sich nur, während es gestoppt ist.";
                    case SPANISH -> "Detén primero a " + genie + ": su directorio home solo cambia mientras está detenido.";
                    case JAPANESE -> "先に " + genie + " を停止してください。ホームディレクトリは停止中しか変わりません。";
                    case CHINESE -> "请先停止 " + genie + "：它的主目录只能在停止时更改。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Send " + genie + " to sleep first: its home changes only while it sleeps.";
                case GERMAN -> "Leg " + genie + " zuerst schlafen: Sein Zuhause ändert sich nur, während er schläft.";
                case SPANISH -> "Duerme primero a " + genie + ": su hogar solo cambia mientras duerme.";
                case JAPANESE -> "先に " + genie + " を眠らせてください。ホームは眠っている間しか変わりません。";
                case CHINESE -> "请先让 " + genie + " 休眠：它的主目录只能在休眠时更改。";
            };
        }

        public String IS_SAVED_ONLY_WHEN_YOU_SAVE_IT_BY_HAND(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is saved only when you save it by hand.";
                case GERMAN -> genie + " wird nur gesichert, wenn du es von Hand tust.";
                case SPANISH -> genie + " solo se guarda cuando lo guardas tú a mano.";
                case JAPANESE -> genie + " は手動で保存したときだけ保存されます。";
                case CHINESE -> genie + " 只在你手动保存时才会保存。";
            };
        }

        public String SAVED_WHENEVER(String genie, String when) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved whenever " + genie + " " + when + ".";
                case GERMAN -> "Wird jedes Mal gesichert, wenn " + genie + " " + when + ".";
                case SPANISH -> "Se guarda cada vez que " + genie + " " + when + ".";
                case JAPANESE -> genie + " が" + when + "たびに保存されます。";
                case CHINESE -> "每当 " + genie + " " + when + "时保存。";
            };
        }

        public String GOING_BACK_KEEPS_HOW_IT_IS_NOW_SO_YOU_CAN_ALWAYS_RETURN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Going back keeps how it is now, so you can always return.";
                case GERMAN -> "Beim Zurückgehen bleibt der jetzige Stand erhalten, du kannst also jederzeit zurückkehren.";
                case SPANISH -> "Volver atrás conserva cómo está ahora, así que siempre puedes regresar.";
                case JAPANESE -> "戻っても今の状態は残るので、いつでも元に戻れます。";
                case CHINESE -> "回退时会保留当前状态，所以你随时可以回来。";
            };
        }

        public String IS_WORKING_YOU_CAN_GO_BACK_ONCE_IT_IS_DONE(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is working. You can go back once it is done.";
                case GERMAN -> genie + " arbeitet. Zurückgehen kannst du, sobald er fertig ist.";
                case SPANISH -> genie + " está trabajando. Podrás volver atrás cuando termine.";
                case JAPANESE -> genie + " は作業中です。終わったら戻れます。";
                case CHINESE -> genie + " 正在工作。等它完成后你就可以回退。";
            };
        }

        public String IS_WAKING_YOU_CAN_GO_BACK_ONCE_IT_IS_AWAKE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is starting. You can go back once it is running.";
                    case GERMAN -> genie + " startet. Zurückgehen kannst du, sobald es läuft.";
                    case SPANISH -> genie + " se está iniciando. Podrás volver atrás cuando esté en marcha.";
                    case JAPANESE -> genie + " を起動しています。実行中になったら戻れます。";
                    case CHINESE -> genie + " 正在启动。等它运行后你就可以回退。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is waking. You can go back once it is awake.";
                case GERMAN -> genie + " wacht auf. Zurückgehen kannst du, sobald er wach ist.";
                case SPANISH -> genie + " se está despertando. Podrás volver atrás cuando esté despierto.";
                case JAPANESE -> genie + " が起きようとしています。起きたら戻れます。";
                case CHINESE -> genie + " 正在醒来。等它醒来后你就可以回退。";
            };
        }

        public String IS_FALLING_ASLEEP_YOU_CAN_GO_BACK_ONCE_IT_IS_ASLEEP(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is stopping. You can go back once it is stopped.";
                    case GERMAN -> genie + " wird gestoppt. Zurückgehen kannst du, sobald es gestoppt ist.";
                    case SPANISH -> genie + " se está deteniendo. Podrás volver atrás cuando esté detenido.";
                    case JAPANESE -> genie + " を停止しています。停止したら戻れます。";
                    case CHINESE -> genie + " 正在停止。等它停止后你就可以回退。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " is going to sleep. You can go back once it is asleep.";
                case GERMAN -> genie + " schläft ein. Zurückgehen kannst du, sobald er schläft.";
                case SPANISH -> genie + " se está durmiendo. Podrás volver atrás cuando esté dormido.";
                case JAPANESE -> genie + " が眠ろうとしています。眠ったら戻れます。";
                case CHINESE -> genie + " 正在入睡。等它睡着后你就可以回退。";
            };
        }

        public String HISTORY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "History";
                case GERMAN -> "Verlauf";
                case SPANISH -> "Historial";
                case JAPANESE -> "履歴";
                case CHINESE -> "历史";
            };
        }

        public String NEW_BRANCH_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "New branch…";
                case GERMAN -> "Neuer Zweig…";
                case SPANISH -> "Nueva rama…";
                case JAPANESE -> "新しいブランチ…";
                case CHINESE -> "新建分支…";
            };
        }

        public String KEEP_HOW_IT_WAS_LAST_SAVED_AS_A_BRANCH_OF_ITS_OWN(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Keep the last snapshot of " + genie + " as a branch of its own, to try something else from there. " + genie + " stays on its current branch";
                    case GERMAN -> "Den letzten Snapshot von " + genie + " als eigenen Zweig behalten, um von dort aus etwas anderes zu versuchen. " + genie + " bleibt auf seinem aktuellen Zweig";
                    case SPANISH -> "Conservar la última instantánea de " + genie + " como una rama propia, para probar otra cosa desde ahí. " + genie + " se queda en su rama actual";
                    case JAPANESE -> genie + " の最後のスナップショットを別のブランチとして残し、そこから別のことを試せるようにします。" + genie + " は現在のブランチに留まります";
                    case CHINESE -> "将 " + genie + " 最近的快照保留为单独的分支，以便从那里尝试别的做法。" + genie + " 仍留在当前分支上";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Keep how " + genie + " was last saved as a branch of "
                    + "its own, to try something else from there. " + genie + " stays where it lives";
                case GERMAN -> "Den zuletzt gesicherten Stand von " + genie + " als eigenen Zweig behalten, um von dort aus etwas anderes zu versuchen. " + genie + " bleibt, wo er zu Hause ist";
                case SPANISH -> "Conservar cómo se guardó " + genie + " por última vez como una rama propia, para probar otra cosa desde ahí. " + genie + " se queda donde vive";
                case JAPANESE -> genie + " を最後に保存した状態を別のブランチとして残し、そこから別のことを試せるようにします。" + genie + " は今のブランチにいたままです";
                case CHINESE -> "将 " + genie + " 最近一次保存的状态保留为单独的分支，以便从那里尝试别的做法。" + genie + " 仍留在原来的分支上";
            };
        }

        public String SAVE_NOW_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save now…";
                case GERMAN -> "Jetzt sichern…";
                case SPANISH -> "Guardar ahora…";
                case JAPANESE -> "今すぐ保存…";
                case CHINESE -> "立即保存…";
            };
        }

        public String KEEP_HOW_THE_GENIE_IS_NOW_AS_A_MOMENT_TO_COME_BACK_TO() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Keep how the sandbox is now as a snapshot to come back to, such as before a big change";
                    case GERMAN -> "Den jetzigen Stand der Sandbox als Snapshot festhalten, um später dorthin zurückzukehren, etwa vor einer großen Änderung";
                    case SPANISH -> "Conservar cómo está el sandbox ahora como una instantánea a la que volver, por ejemplo antes de un cambio grande";
                    case JAPANESE -> "サンドボックスの今の状態を、あとで戻れるスナップショットとして残します。大きな変更の前などに";
                    case CHINESE -> "将沙箱当前的状态保留为可以回来的快照，例如在做大改动之前";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Keep how the genie is now as a moment to come back to, such as before a big change";
                case GERMAN -> "Den jetzigen Stand des Dschinns festhalten, um später dorthin zurückzukehren, etwa vor einer großen Änderung";
                case SPANISH -> "Conservar cómo está el genio ahora como un momento al que volver, por ejemplo antes de un cambio grande";
                case JAPANESE -> "ジーニーの今の状態を、あとで戻れる時点として残します。大きな変更の前などに";
                case CHINESE -> "将精灵当前的状态保留为可以回来的保存点，例如在做大改动之前";
            };
        }

        public String HOW_IT_WAS_BEFORE_IS_KEPT_SO_YOU_CAN_RETURN_TO_IT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "How it was before is kept, so you can return to it.";
                case GERMAN -> "Der vorherige Stand bleibt erhalten, du kannst also dorthin zurückkehren.";
                case SPANISH -> "Cómo estaba antes se conserva, así que puedes volver a ello.";
                case JAPANESE -> "以前の状態は残っているので、そこに戻れます。";
                case CHINESE -> "之前的状态已保留，你可以回到那里。";
            };
        }

        public String UNDO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Undo";
                case GERMAN -> "Rückgängig";
                case SPANISH -> "Deshacer";
                case JAPANESE -> "元に戻す";
                case CHINESE -> "撤销";
            };
        }

        public String GO_BACK_TO_HOW_IT_WAS_BEFORE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Go back to how it was before";
                case GERMAN -> "Zum vorherigen Stand zurückkehren";
                case SPANISH -> "Volver a cómo estaba antes";
                case JAPANESE -> "以前の状態に戻す";
                case CHINESE -> "回到之前的状态";
            };
        }

        public String NAMES_LISTED(List<String> names) {
            return switch (lang.spoken()) {
                case ENGLISH -> listedInEnglish(names);
                case GERMAN -> listedInGerman(names);
                case SPANISH -> listedInSpanish(names);
                case JAPANESE -> listedInJapanese(names);
                case CHINESE -> listedInChinese(names);
            };
        }

        public String THEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "then";
                case GERMAN -> "dann";
                case SPANISH -> "luego";
                case JAPANESE -> "その後";
                case CHINESE -> "然后";
            };
        }

        public String WHAT_CHANGED_SINCE_THE_NEWEST_MOMENT_WAS_NEVER_SAVED_AND_IS_LOST(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "What changed in " + genie + "'s home directory since the newest snapshot was never saved, and is lost.";
                    case GERMAN -> "Was sich im Home-Verzeichnis von " + genie + " seit dem neuesten Snapshot geändert hat, wurde nie gesichert und ist verloren.";
                    case SPANISH -> "Lo que cambió en el directorio home de " + genie + " desde la instantánea más reciente nunca se guardó, y se pierde.";
                    case JAPANESE -> "最新のスナップショット以降に " + genie + " のホームディレクトリで変わった内容は保存されておらず、失われます。";
                    case CHINESE -> genie + " 的主目录自最新快照以来的更改从未保存，将会丢失。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "What changed in " + genie + "'s home since the newest moment was never saved, and is lost.";
                case GERMAN -> "Was sich im Zuhause von " + genie + " seit dem neuesten Stand geändert hat, wurde nie gesichert und ist verloren.";
                case SPANISH -> "Lo que cambió en el hogar de " + genie + " desde el momento más reciente nunca se guardó, y se pierde.";
                case JAPANESE -> "最新の時点以降に " + genie + " のホームで変わった内容は保存されておらず、失われます。";
                case CHINESE -> genie + " 的主目录自最新保存点以来的更改从未保存，将会丢失。";
            };
        }

        public String RESET_TO_HOW_IT_WAS(String branch, String when) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Reset " + branch + " to how it was " + when + "?";
                case GERMAN -> branch + " auf den Stand zurücksetzen, wie er " + when + " war?";
                case SPANISH -> "¿Restablecer " + branch + " a como estaba " + when + "?";
                case JAPANESE -> branch + " を" + when + "の状態にリセットしますか？";
                case CHINESE -> "要将 " + branch + " 重置为" + when + "时的状态吗？";
            };
        }

        public String MOMENTS_AFTER_IT_LEAVE(int count, String branch) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> count == 0 ? "No snapshot comes after it on " + branch + "." : count == 1 ? "The snapshot after it leaves " + branch + "." : "The " + count + " snapshots after it leave " + branch + ".";
                    case GERMAN -> count == 0 ? "Auf " + branch + " folgt danach kein Snapshot mehr." : count == 1 ? "Der Snapshot danach verschwindet von " + branch + "." : "Die " + count + " Snapshots danach verschwinden von " + branch + ".";
                    case SPANISH -> count == 0 ? "No hay ninguna instantánea después en " + branch + "." : count == 1 ? "La instantánea siguiente sale de " + branch + "." : "Las " + count + " instantáneas siguientes salen de " + branch + ".";
                    case JAPANESE -> count == 0 ? branch + " には、この後のスナップショットはありません。" : "この後の " + count + " 個のスナップショットが " + branch + " から外れます。";
                    case CHINESE -> count == 0 ? branch + " 上在它之后没有快照。" : "它之后的 " + count + " 个快照将从 " + branch + " 上移除。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    count == 0 ? "No moment comes after it on " + branch + "."
                    : count == 1 ? "The moment after it leaves " + branch + "."
                    : "The " + count + " moments after it leave " + branch + ".";
                case GERMAN -> count == 0 ? "Auf " + branch + " folgt danach kein Stand mehr." : count == 1 ? "Der Stand danach verschwindet von " + branch + "." : "Die " + count + " Stände danach verschwinden von " + branch + ".";
                case SPANISH -> count == 0 ? "No hay ningún momento después en " + branch + "." : count == 1 ? "El momento siguiente sale de " + branch + "." : "Los " + count + " momentos siguientes salen de " + branch + ".";
                case JAPANESE -> count == 0 ? branch + " には、この後の時点はありません。" : "この後の " + count + " 個の時点が " + branch + " から外れます。";
                case CHINESE -> count == 0 ? branch + " 上在它之后没有保存点。" : "它之后的 " + count + " 个保存点将从 " + branch + " 上移除。";
            };
        }

        public String A_RESET_KEEPS_NO_COPY_SO_IT_CANNOT_BE_UNDONE() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "A reset keeps no copy, so it cannot be undone; snapshots also on another branch stay there. Going back instead keeps how it is now as a snapshot of its own.";
                    case GERMAN -> "Beim Zurücksetzen bleibt keine Kopie, es lässt sich also nicht rückgängig machen; Snapshots, die auch auf einem anderen Zweig liegen, bleiben dort. Zurückgehen dagegen hält den jetzigen Stand als eigenen Snapshot fest.";
                    case SPANISH -> "Restablecer no guarda ninguna copia, así que no se puede deshacer; las instantáneas que también están en otra rama se quedan allí. Volver atrás, en cambio, conserva cómo está ahora como una instantánea propia.";
                    case JAPANESE -> "リセットはコピーを残さないため、元に戻せません。ほかのブランチにもあるスナップショットは、そこに残ります。代わりに「戻る」を使えば、今の状態が独立したスナップショットとして残ります。";
                    case CHINESE -> "重置不会保留副本，因此无法撤销；同时也在其他分支上的快照会保留在那里。而回退则会把当前状态另存为一个快照。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "A reset keeps no copy, so it cannot be undone; moments also on another branch stay there. "
                    + "Going back instead keeps how it is now as a moment of its own.";
                case GERMAN -> "Beim Zurücksetzen bleibt keine Kopie, es lässt sich also nicht rückgängig machen; Stände, die auch auf einem anderen Zweig liegen, bleiben dort. Zurückgehen dagegen hält den jetzigen Stand als eigenen Stand fest.";
                case SPANISH -> "Restablecer no guarda ninguna copia, así que no se puede deshacer; los momentos que también están en otra rama se quedan allí. Volver atrás, en cambio, conserva cómo está ahora como un momento propio.";
                case JAPANESE -> "リセットはコピーを残さないため、元に戻せません。ほかのブランチにもある時点は、そこに残ります。代わりに「戻る」を使えば、今の状態が独立した時点として残ります。";
                case CHINESE -> "重置不会保留副本，因此无法撤销；同时也在其他分支上的保存点会保留在那里。而回退则会把当前状态另存为一个保存点。";
            };
        }

        public String RESET(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Reset " + branch;
                case GERMAN -> branch + " zurücksetzen";
                case SPANISH -> "Restablecer " + branch;
                case JAPANESE -> branch + " をリセット";
                case CHINESE -> "重置 " + branch;
            };
        }

        public String DELETE_THE_BRANCH(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete the branch " + branch + "?";
                case GERMAN -> "Den Zweig " + branch + " löschen?";
                case SPANISH -> "¿Eliminar la rama " + branch + "?";
                case JAPANESE -> "ブランチ " + branch + " を削除しますか？";
                case CHINESE -> "要删除分支 " + branch + " 吗？";
            };
        }

        public String MOMENTS_ON_IT_ALONE_GO_WITH_IT(int count, String branch) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> count == 0 ? "Every snapshot on it is on another branch too, so no snapshot is lost." : count == 1 ? "One snapshot is on " + branch + " alone, and goes with it." : count + " snapshots are on " + branch + " alone, and go with it.";
                    case GERMAN -> count == 0 ? "Jeder Snapshot darauf liegt auch auf einem anderen Zweig, es geht also keiner verloren." : count == 1 ? "Ein Snapshot liegt nur auf " + branch + " und verschwindet mit ihm." : count + " Snapshots liegen nur auf " + branch + " und verschwinden mit ihm.";
                    case SPANISH -> count == 0 ? "Todas sus instantáneas están también en otra rama, así que no se pierde ninguna." : count == 1 ? "Una instantánea solo está en " + branch + ", y se va con ella." : count + " instantáneas solo están en " + branch + ", y se van con ella.";
                    case JAPANESE -> count == 0 ? "このブランチのスナップショットはすべてほかのブランチにもあるので、失われるスナップショットはありません。" : branch + " にしかないスナップショットが " + count + " 個あり、ブランチと一緒に削除されます。";
                    case CHINESE -> count == 0 ? "它上面的每个快照也都在其他分支上，因此不会丢失任何快照。" : "有 " + count + " 个快照只在 " + branch + " 上，会随它一起删除。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    count == 0 ? "Every moment on it is on another branch too, so no moment is lost."
                    : count == 1 ? "One moment is on " + branch + " alone, and goes with it."
                    : count + " moments are on " + branch + " alone, and go with it.";
                case GERMAN -> count == 0 ? "Jeder Stand darauf liegt auch auf einem anderen Zweig, es geht also keiner verloren." : count == 1 ? "Ein Stand liegt nur auf " + branch + " und verschwindet mit ihm." : count + " Stände liegen nur auf " + branch + " und verschwinden mit ihm.";
                case SPANISH -> count == 0 ? "Todos sus momentos están también en otra rama, así que no se pierde ninguno." : count == 1 ? "Un momento solo está en " + branch + ", y se va con ella." : count + " momentos solo están en " + branch + ", y se van con ella.";
                case JAPANESE -> count == 0 ? "このブランチの時点はすべてほかのブランチにもあるので、失われる時点はありません。" : branch + " にしかない時点が " + count + " 個あり、ブランチと一緒に削除されます。";
                case CHINESE -> count == 0 ? "它上面的每个保存点也都在其他分支上，因此不会丢失任何保存点。" : "有 " + count + " 个保存点只在 " + branch + " 上，会随它一起删除。";
            };
        }

        public String DELETE(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete " + branch;
                case GERMAN -> branch + " löschen";
                case SPANISH -> "Eliminar " + branch;
                case JAPANESE -> branch + " を削除";
                case CHINESE -> "删除 " + branch;
            };
        }

        public String DELETE_THE_OLDEST_MOMENTS(int count) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Delete the " + (count == 1 ? "oldest snapshot" : count + " oldest snapshots") + "?";
                    case GERMAN -> count == 1 ? "Den ältesten Snapshot löschen?" : "Die " + count + " ältesten Snapshots löschen?";
                    case SPANISH -> count == 1 ? "¿Eliminar la instantánea más antigua?" : "¿Eliminar las " + count + " instantáneas más antiguas?";
                    case JAPANESE -> count == 1 ? "最も古いスナップショットを削除しますか？" : "最も古い " + count + " 個のスナップショットを削除しますか？";
                    case CHINESE -> count == 1 ? "要删除最早的快照吗？" : "要删除最早的 " + count + " 个快照吗？";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete the " + (count == 1 ? "oldest moment" : count + " oldest moments") + "?";
                case GERMAN -> count == 1 ? "Den ältesten Stand löschen?" : "Die " + count + " ältesten Stände löschen?";
                case SPANISH -> count == 1 ? "¿Eliminar el momento más antiguo?" : "¿Eliminar los " + count + " momentos más antiguos?";
                case JAPANESE -> count == 1 ? "最も古い時点を削除しますか？" : "最も古い " + count + " 個の時点を削除しますか？";
                case CHINESE -> count == 1 ? "要删除最早的保存点吗？" : "要删除最早的 " + count + " 个保存点吗？";
            };
        }

        public String THEY_DO_NOT_FIT_WITHIN_HOW_FAR_THE_HISTORY_MAY_GROW(int count, String branches, String frees) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> (count == 1 ? "It does" : "They do") + " not fit within how far the history may grow" + (branches.isEmpty() ? "" : ", on " + branches) + ". Deleting " + (count == 1 ? "it" : "them") + " frees " + frees + ". Each branch keeps its newest snapshot, and the next save would delete them anyway.";
                    case GERMAN -> (count == 1 ? "Er passt" : "Sie passen") + " nicht mehr in den Platz, den der Verlauf belegen darf" + (branches.isEmpty() ? "" : " (auf " + branches + ")") + ". Das Löschen gibt " + frees + " frei. Jeder Zweig behält seinen neuesten Snapshot, und die nächste Sicherung würde " + (count == 1 ? "ihn" : "sie") + " ohnehin löschen.";
                    case SPANISH -> (count == 1 ? "No cabe" : "No caben") + " en el espacio que puede ocupar el historial" + (branches.isEmpty() ? "" : ", en " + branches) + ". " + (count == 1 ? "Eliminarla" : "Eliminarlas") + " libera " + frees + ". Cada rama conserva su instantánea más reciente, y el próximo guardado " + (count == 1 ? "la" : "las") + " eliminaría de todos modos.";
                    case JAPANESE -> "履歴に許された容量に収まりません" + (branches.isEmpty() ? "" : "（" + branches + "）") + "。削除すると " + frees + " 空きます。各ブランチの最新のスナップショットは残ります。削除しなくても、次に保存するときに削除されます。";
                    case CHINESE -> (count == 1 ? "它" : "它们") + "超出了历史允许占用的空间" + (branches.isEmpty() ? "" : "（位于 " + branches + "）") + "。删除后可释放 " + frees + "。每个分支都会保留最新的快照，而且下次保存时也会删除" + (count == 1 ? "它" : "它们") + "。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    (count == 1 ? "It does" : "They do") + " not fit within how far the history may grow"
                    + (branches.isEmpty() ? "" : ", on " + branches) + ". Deleting "
                    + (count == 1 ? "it" : "them") + " frees " + frees
                    + ". Each branch keeps its newest moment, and the next save would delete them anyway.";
                case GERMAN -> (count == 1 ? "Er passt" : "Sie passen") + " nicht mehr in den Platz, den der Verlauf belegen darf" + (branches.isEmpty() ? "" : " (auf " + branches + ")") + ". Das Löschen gibt " + frees + " frei. Jeder Zweig behält seinen neuesten Stand, und die nächste Sicherung würde " + (count == 1 ? "ihn" : "sie") + " ohnehin löschen.";
                case SPANISH -> (count == 1 ? "No cabe" : "No caben") + " en el espacio que puede ocupar el historial" + (branches.isEmpty() ? "" : ", en " + branches) + ". " + (count == 1 ? "Eliminarlo" : "Eliminarlos") + " libera " + frees + ". Cada rama conserva su momento más reciente, y el próximo guardado " + (count == 1 ? "lo" : "los") + " eliminaría de todos modos.";
                case JAPANESE -> "履歴に許された容量に収まりません" + (branches.isEmpty() ? "" : "（" + branches + "）") + "。削除すると " + frees + " 空きます。各ブランチの最新の時点は残ります。削除しなくても、次に保存するときに削除されます。";
                case CHINESE -> (count == 1 ? "它" : "它们") + "超出了历史允许占用的空间" + (branches.isEmpty() ? "" : "（位于 " + branches + "）") + "。删除后可释放 " + frees + "。每个分支都会保留最新的保存点，而且下次保存时也会删除" + (count == 1 ? "它" : "它们") + "。";
            };
        }

        public String DELETE_THEM(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete " + (count == 1 ? "it" : "them");
                case GERMAN -> count == 1 ? "Ihn löschen" : "Sie löschen";
                case SPANISH -> count == 1 ? "Eliminarlo" : "Eliminarlos";
                case JAPANESE -> "削除する";
                case CHINESE -> "删除";
            };
        }

        public String CANCEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Cancel";
                case GERMAN -> "Abbrechen";
                case SPANISH -> "Cancelar";
                case JAPANESE -> "キャンセル";
                case CHINESE -> "取消";
            };
        }

        public String GO_BACK_INSTEAD() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Go back instead";
                case GERMAN -> "Lieber zurückgehen";
                case SPANISH -> "Mejor volver atrás";
                case JAPANESE -> "代わりに戻る";
                case CHINESE -> "改为回退";
            };
        }

        public String BRING_IT_BACK_TO_THAT_MOMENT_AND_KEEP_HOW_IT_IS_NOW() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Bring it back to that snapshot, and keep how it is now as a snapshot you can return to";
                    case GERMAN -> "Zu diesem Snapshot zurückkehren und den jetzigen als Snapshot behalten, zu dem du zurückkannst";
                    case SPANISH -> "Devolverlo a esa instantánea y conservar cómo está ahora como una instantánea a la que puedes volver";
                    case JAPANESE -> "そのスナップショットに戻し、今の状態は戻れるスナップショットとして残します";
                    case CHINESE -> "回到那个快照，并把当前状态保留为可以回来的快照";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Bring it back to that moment, and keep how it is now as a moment you can return to";
                case GERMAN -> "Zu diesem Stand zurückkehren und den jetzigen als Stand behalten, zu dem du zurückkannst";
                case SPANISH -> "Devolverlo a ese momento y conservar cómo está ahora como un momento al que puedes volver";
                case JAPANESE -> "その時点に戻し、今の状態は戻れる時点として残します";
                case CHINESE -> "回到那个保存点，并把当前状态保留为可以回来的保存点";
            };
        }

        public String SHOW_ONLY_THE_NEWEST_MOMENTS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Show only the newest snapshots";
                    case GERMAN -> "Nur die neuesten Snapshots zeigen";
                    case SPANISH -> "Mostrar solo las instantáneas más recientes";
                    case JAPANESE -> "最新のスナップショットだけを表示";
                    case CHINESE -> "只显示最新的快照";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Show only the newest moments";
                case GERMAN -> "Nur die neuesten Stände zeigen";
                case SPANISH -> "Mostrar solo los momentos más recientes";
                case JAPANESE -> "最新の時点だけを表示";
                case CHINESE -> "只显示最新的保存点";
            };
        }

        public String SHOW_EARLIER_MOMENTS(int count) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Show " + count + " earlier " + (count == 1 ? "snapshot" : "snapshots");
                    case GERMAN -> count + (count == 1 ? " früheren Snapshot zeigen" : " frühere Snapshots zeigen");
                    case SPANISH -> "Mostrar " + count + (count == 1 ? " instantánea anterior" : " instantáneas anteriores");
                    case JAPANESE -> "以前のスナップショットを " + count + " 個表示";
                    case CHINESE -> "显示更早的 " + count + " 个快照";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Show " + count + " earlier " + (count == 1 ? "moment" : "moments");
                case GERMAN -> count + (count == 1 ? " früheren Stand zeigen" : " frühere Stände zeigen");
                case SPANISH -> "Mostrar " + count + (count == 1 ? " momento anterior" : " momentos anteriores");
                case JAPANESE -> "以前の時点を " + count + " 個表示";
                case CHINESE -> "显示更早的 " + count + " 个保存点";
            };
        }

        public String MOMENTS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "SNAPSHOTS";
                    case GERMAN -> "SNAPSHOTS";
                    case SPANISH -> "INSTANTÁNEAS";
                    case JAPANESE -> "スナップショット";
                    case CHINESE -> "快照";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "MOMENTS";
                case GERMAN -> "STÄNDE";
                case SPANISH -> "MOMENTOS";
                case JAPANESE -> "時点";
                case CHINESE -> "保存点";
            };
        }

        public String READING_THE_HISTORY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Reading the history…";
                case GERMAN -> "Lese den Verlauf…";
                case SPANISH -> "Leyendo el historial…";
                case JAPANESE -> "履歴を読み込み中…";
                case CHINESE -> "正在读取历史…";
            };
        }

        public String NOTHING_SAVED_YET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing saved yet";
                case GERMAN -> "Noch nichts gesichert";
                case SPANISH -> "Aún no hay nada guardado";
                case JAPANESE -> "まだ何も保存されていません";
                case CHINESE -> "还没有保存任何内容";
            };
        }

        public String ITS_HOME_IS_SAVED_THE_FIRST_TIME_IT_WAKES(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + "'s home directory is saved the first time it starts, and from then on whenever something changed. Each save is a snapshot you can bring it back to.";
                    case GERMAN -> "Das Home-Verzeichnis von " + genie + " wird beim ersten Start gesichert und danach immer, wenn sich etwas geändert hat. Jede Sicherung ist ein Snapshot, zu dem du es zurückbringen kannst.";
                    case SPANISH -> "El directorio home de " + genie + " se guarda la primera vez que se inicia y, a partir de ahí, cada vez que algo cambia. Cada guardado es una instantánea a la que puedes devolverlo.";
                    case JAPANESE -> genie + " のホームディレクトリは初めて起動したときに保存され、その後は何かが変わるたびに保存されます。保存したスナップショットには、いつでも戻せます。";
                    case CHINESE -> genie + " 的主目录会在它第一次启动时保存，此后每当有变化时都会保存。每次保存都是一个可以回到的快照。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    genie + "'s home is saved the first time it wakes, and from then on "
                    + "whenever something changed. Each save is a moment you can bring it back to.";
                case GERMAN -> "Das Zuhause von " + genie + " wird beim ersten Aufwachen gesichert und danach immer, wenn sich etwas geändert hat. Jede Sicherung ist ein Stand, zu dem du ihn zurückbringen kannst.";
                case SPANISH -> "El hogar de " + genie + " se guarda la primera vez que despierta y, a partir de ahí, cada vez que algo cambia. Cada guardado es un momento al que puedes devolverlo.";
                case JAPANESE -> genie + " のホームは初めて起きたときに保存され、その後は何かが変わるたびに保存されます。保存した時点には、いつでも戻せます。";
                case CHINESE -> genie + " 的主目录会在它第一次醒来时保存，此后每当有变化时都会保存。每次保存都是一个可以回到的保存点。";
            };
        }

        public String HOW_IT_IS_NOW_ON_BRANCH(String genie, String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "How " + genie + " is now" + (branch.isEmpty() ? "" : ", on " + branch);
                case GERMAN -> "So ist " + genie + " jetzt" + (branch.isEmpty() ? "" : ", auf " + branch);
                case SPANISH -> "Cómo está " + genie + " ahora" + (branch.isEmpty() ? "" : ", en " + branch);
                case JAPANESE -> genie + " の現在の状態" + (branch.isEmpty() ? "" : "（" + branch + "）");
                case CHINESE -> genie + " 的当前状态" + (branch.isEmpty() ? "" : "（" + branch + "）");
            };
        }

        public String NOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "now";
                case GERMAN -> "jetzt";
                case SPANISH -> "ahora";
                case JAPANESE -> "現在";
                case CHINESE -> "现在";
            };
        }

        public String LIVES_HERE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "(" + genie + " is here)";
                    case GERMAN -> "(" + genie + " ist hier)";
                    case SPANISH -> "(" + genie + " está aquí)";
                    case JAPANESE -> "（" + genie + " はここにいます）";
                    case CHINESE -> "（" + genie + " 位于此处）";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "(" + genie + " lives here)";
                case GERMAN -> "(" + genie + " ist hier zu Hause)";
                case SPANISH -> "(" + genie + " vive aquí)";
                case JAPANESE -> "（" + genie + " はここにいます）";
                case CHINESE -> "（" + genie + " 位于此处）";
            };
        }

        public String AND_MORE(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "and " + count + " more";
                case GERMAN -> "und " + count + " weitere";
                case SPANISH -> "y " + count + " más";
                case JAPANESE -> "ほか " + count + " 個";
                case CHINESE -> "以及另外 " + count + " 个";
            };
        }

        public String CLICK_A_LINE_TO_SHOW_IT_HERE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click a line to show it here";
                case GERMAN -> "Klicke auf eine Linie, um sie hier zu zeigen";
                case SPANISH -> "Haz clic en una línea para mostrarla aquí";
                case JAPANESE -> "線をクリックすると、ここに表示します";
                case CHINESE -> "点击一条线即可在此显示";
            };
        }

        public String STAND_HERE(List<String> branches) {
            return switch (lang.spoken()) {
                case ENGLISH -> listedInEnglish(branches) + (branches.size() == 1 ? " stands here" : " stand here");
                case GERMAN -> (branches.size() == 1 ? "Hier steht " : "Hier stehen ") + listedInGerman(branches);
                case SPANISH -> listedInSpanish(branches) + (branches.size() == 1 ? " está aquí" : " están aquí");
                case JAPANESE -> listedInJapanese(branches) + " がここにあります";
                case CHINESE -> listedInChinese(branches) + " 在这里";
            };
        }

        public String CLICK_AGAIN_TO_CLOSE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click again to close";
                case GERMAN -> "Nochmals klicken zum Schließen";
                case SPANISH -> "Haz clic otra vez para cerrar";
                case JAPANESE -> "もう一度クリックで閉じる";
                case CHINESE -> "再次点击关闭";
            };
        }

        public String CLICK_TO_GO_BACK_TO_THIS_MOMENT_START_A_BRANCH_FROM_IT_OR_OPEN_ITS_CONVERSATION() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Click to go back to this snapshot, start a branch from it, or open its conversation";
                    case GERMAN -> "Klicken, um zu diesem Snapshot zurückzukehren, einen Zweig davon abzuleiten oder sein Gespräch zu öffnen";
                    case SPANISH -> "Haz clic para volver a esta instantánea, empezar una rama desde ella o abrir su conversación";
                    case JAPANESE -> "クリックすると、このスナップショットに戻る、ここからブランチを作る、このスナップショットの会話を開く、のいずれかを選べます";
                    case CHINESE -> "点击可回到此快照、从这里创建分支，或打开它的对话";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to go back to this moment, start a branch from it, or open its conversation";
                case GERMAN -> "Klicken, um zu diesem Stand zurückzukehren, einen Zweig davon abzuleiten oder sein Gespräch zu öffnen";
                case SPANISH -> "Haz clic para volver a este momento, empezar una rama desde él o abrir su conversación";
                case JAPANESE -> "クリックすると、この時点に戻る、ここからブランチを作る、この時点の会話を開く、のいずれかを選べます";
                case CHINESE -> "点击可回到此保存点、从这里创建分支，或打开它的对话";
            };
        }

        public String GO_BACK_TO_THIS_MOMENT_ELLIPSIS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Go back to this snapshot…";
                    case GERMAN -> "Zu diesem Snapshot zurück…";
                    case SPANISH -> "Volver a esta instantánea…";
                    case JAPANESE -> "このスナップショットに戻る…";
                    case CHINESE -> "回到此快照…";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Go back to this moment…";
                case GERMAN -> "Zu diesem Stand zurück…";
                case SPANISH -> "Volver a este momento…";
                case JAPANESE -> "この時点に戻る…";
                case CHINESE -> "回到此保存点…";
            };
        }

        public String BRING_ITS_FILES_AND_CONVERSATIONS_BACK_TO_HOW_THEY_WERE_THEN() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Bring its files and conversations back to how they were then";
                case GERMAN -> "Seine Dateien und Gespräche auf den damaligen Stand zurückbringen";
                case SPANISH -> "Devolver sus archivos y conversaciones a como estaban entonces";
                case JAPANESE -> "ファイルと会話を当時の状態に戻します";
                case CHINESE -> "将它的文件和对话恢复到当时的样子";
            };
        }

        public String START_A_BRANCH_HERE_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Start a branch here…";
                case GERMAN -> "Hier einen Zweig beginnen…";
                case SPANISH -> "Empezar una rama aquí…";
                case JAPANESE -> "ここからブランチを作成…";
                case CHINESE -> "从这里创建分支…";
            };
        }

        public String KEEP_THIS_MOMENT_AS_A_BRANCH_OF_ITS_OWN(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Keep this snapshot as a branch of its own, to try something else from here. " + genie + " stays on its current branch";
                    case GERMAN -> "Diesen Snapshot als eigenen Zweig behalten, um von hier aus etwas anderes zu versuchen. " + genie + " bleibt auf seinem aktuellen Zweig";
                    case SPANISH -> "Conservar esta instantánea como una rama propia, para probar otra cosa desde aquí. " + genie + " se queda en su rama actual";
                    case JAPANESE -> "このスナップショットを別のブランチとして残し、ここから別のことを試せるようにします。" + genie + " は現在のブランチに留まります";
                    case CHINESE -> "将此快照保留为单独的分支，以便从这里尝试别的做法。" + genie + " 仍留在当前分支上";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Keep this moment as a branch of its own, to try something else from here. " + genie + " stays where it lives";
                case GERMAN -> "Diesen Stand als eigenen Zweig behalten, um von hier aus etwas anderes zu versuchen. " + genie + " bleibt, wo er zu Hause ist";
                case SPANISH -> "Conservar este momento como una rama propia, para probar otra cosa desde aquí. " + genie + " se queda donde vive";
                case JAPANESE -> "この時点を別のブランチとして残し、ここから別のことを試せるようにします。" + genie + " は今のブランチにいたままです";
                case CHINESE -> "将此保存点保留为单独的分支，以便从这里尝试别的做法。" + genie + " 仍留在原来的分支上";
            };
        }

        public String RESET_TO_HERE_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Reset to here…";
                case GERMAN -> "Hierher zurücksetzen…";
                case SPANISH -> "Restablecer hasta aquí…";
                case JAPANESE -> "ここまでリセット…";
                case CHINESE -> "重置到这里…";
            };
        }

        public String TAKE_EVERY_MOMENT_AFTER_THIS_ONE_OFF_THE_BRANCH_FOR_GOOD() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Take every snapshot after this one off the branch, for good. You are asked first";
                    case GERMAN -> "Alle Snapshots nach diesem endgültig vom Zweig nehmen. Du wirst vorher gefragt";
                    case SPANISH -> "Quitar de la rama, para siempre, todas las instantáneas posteriores a esta. Antes se te pregunta";
                    case JAPANESE -> "このスナップショットより後のスナップショットをすべて、ブランチから完全に外します。実行前に確認があります";
                    case CHINESE -> "将此快照之后的所有快照从分支上永久移除。操作前会先询问你";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Take every moment after this one off the branch, for good. You are asked first";
                case GERMAN -> "Alle Stände nach diesem endgültig vom Zweig nehmen. Du wirst vorher gefragt";
                case SPANISH -> "Quitar de la rama, para siempre, todos los momentos posteriores a este. Antes se te pregunta";
                case JAPANESE -> "この時点より後の時点をすべて、ブランチから完全に外します。実行前に確認があります";
                case CHINESE -> "将此保存点之后的所有保存点从分支上永久移除。操作前会先询问你";
            };
        }

        public String OPEN_THE_CONVERSATION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Open the conversation";
                case GERMAN -> "Gespräch öffnen";
                case SPANISH -> "Abrir la conversación";
                case JAPANESE -> "会話を開く";
                case CHINESE -> "打开对话";
            };
        }

        public String LIVES_ON_IT_AND_EVERY_SAVE_GOES_THERE(String genie, String branch) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is on " + branch + ", and every save goes there. Click another branch, or its line, to look at it.";
                    case GERMAN -> genie + " ist auf " + branch + ", und jede Sicherung landet dort. Klicke auf einen anderen Zweig oder seine Linie, um ihn anzusehen.";
                    case SPANISH -> genie + " está en " + branch + ", y cada guardado va allí. Haz clic en otra rama, o en su línea, para verla.";
                    case JAPANESE -> genie + " は " + branch + " 上にあり、保存はすべてそこに入ります。ほかのブランチやその線をクリックすると、そのブランチを見られます。";
                    case CHINESE -> genie + " 位于 " + branch + " 上，每次保存都会存到那里。点击其他分支或它的线即可查看。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " lives on " + branch + ", and every save goes there. Click another branch, or its line, to look at it.";
                case GERMAN -> genie + " ist auf " + branch + " zu Hause, und jede Sicherung landet dort. Klicke auf einen anderen Zweig oder seine Linie, um ihn anzusehen.";
                case SPANISH -> genie + " vive en " + branch + ", y cada guardado va allí. Haz clic en otra rama, o en su línea, para verla.";
                case JAPANESE -> genie + " は " + branch + " にいて、保存はすべてそこに入ります。ほかのブランチやその線をクリックすると、そのブランチを見られます。";
                case CHINESE -> genie + " 位于 " + branch + " 上，每次保存都会存到那里。点击其他分支或它的线即可查看。";
            };
        }

        public String YOU_ARE_LOOKING_AT(String shown, String genie, String home) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "You are looking at " + shown + ". " + genie + " is on " + home + ", and stays there until you move it.";
                    case GERMAN -> "Du siehst dir " + shown + " an. " + genie + " ist auf " + home + " und bleibt dort, bis du es verschiebst.";
                    case SPANISH -> "Estás viendo " + shown + ". " + genie + " está en " + home + ", y se queda allí hasta que lo muevas.";
                    case JAPANESE -> shown + " を表示しています。" + genie + " は " + home + " 上にあり、あなたが移すまでそこにいます。";
                    case CHINESE -> "你正在查看 " + shown + "。" + genie + " 位于 " + home + " 上，在你移动它之前会一直留在那里。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "You are looking at " + shown + ". " + genie + " lives on " + home + ", and stays there until you move it.";
                case GERMAN -> "Du siehst dir " + shown + " an. " + genie + " ist auf " + home + " zu Hause und bleibt dort, bis du ihn umziehen lässt.";
                case SPANISH -> "Estás viendo " + shown + ". " + genie + " vive en " + home + ", y se queda allí hasta que lo muevas.";
                case JAPANESE -> shown + " を表示しています。" + genie + " は " + home + " にいて、あなたが移すまでそこにいます。";
                case CHINESE -> "你正在查看 " + shown + "。" + genie + " 位于 " + home + " 上，在你移动它之前会一直留在那里。";
            };
        }

        public String MOVE_TO_ELLIPSIS(String genie, String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Move " + genie + " to " + branch + "…";
                case GERMAN -> genie + " nach " + branch + " umziehen lassen…";
                case SPANISH -> "Mover a " + genie + " a " + branch + "…";
                case JAPANESE -> genie + " を " + branch + " に移す…";
                case CHINESE -> "将 " + genie + " 移到 " + branch + "…";
            };
        }

        public String MAKE_THIS_BRANCH_THE_GENIES_HOME() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Make this branch the sandbox's home directory: its files and conversations become this branch's newest snapshot";
                    case GERMAN -> "Diesen Zweig zum Home-Verzeichnis der Sandbox machen: Seine Dateien und Gespräche werden zum neuesten Snapshot dieses Zweigs";
                    case SPANISH -> "Hacer de esta rama el directorio home del sandbox: sus archivos y conversaciones pasan a ser los de la instantánea más reciente de esta rama";
                    case JAPANESE -> "このブランチをサンドボックスのホームディレクトリにします。ファイルと会話は、このブランチの最新のスナップショットのものになります";
                    case CHINESE -> "让这个分支成为沙箱的主目录：它的文件和对话将变成此分支最新快照的内容";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Make this branch the genie's home: its files and conversations become this branch's newest moment";
                case GERMAN -> "Diesen Zweig zum Zuhause des Dschinns machen: Seine Dateien und Gespräche werden zum neuesten Stand dieses Zweigs";
                case SPANISH -> "Hacer de esta rama el hogar del genio: sus archivos y conversaciones pasan a ser los del momento más reciente de esta rama";
                case JAPANESE -> "このブランチをジーニーの居場所にします。ファイルと会話は、このブランチの最新の時点のものになります";
                case CHINESE -> "让精灵移到这个分支：它的文件和对话将变成此分支最新保存点的内容";
            };
        }

        public String DELETE_ELLIPSIS(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete " + branch + "…";
                case GERMAN -> branch + " löschen…";
                case SPANISH -> "Eliminar " + branch + "…";
                case JAPANESE -> branch + " を削除…";
                case CHINESE -> "删除 " + branch + "…";
            };
        }

        public String DELETE_THIS_BRANCH_YOU_ARE_TOLD_FIRST_HOW_MANY_MOMENTS_ONLY_IT_HOLDS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Delete this branch. You are told first how many snapshots only it holds";
                    case GERMAN -> "Diesen Zweig löschen. Vorher erfährst du, wie viele Snapshots nur auf ihm liegen";
                    case SPANISH -> "Eliminar esta rama. Antes se te dice cuántas instantáneas solo están en ella";
                    case JAPANESE -> "このブランチを削除します。その前に、このブランチにしかないスナップショットがいくつあるかを表示します";
                    case CHINESE -> "删除此分支。删除前会告诉你有多少快照只在它上面";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete this branch. You are told first how many moments only it holds";
                case GERMAN -> "Diesen Zweig löschen. Vorher erfährst du, wie viele Stände nur auf ihm liegen";
                case SPANISH -> "Eliminar esta rama. Antes se te dice cuántos momentos solo están en ella";
                case JAPANESE -> "このブランチを削除します。その前に、このブランチにしかない時点がいくつあるかを表示します";
                case CHINESE -> "删除此分支。删除前会告诉你有多少保存点只在它上面";
            };
        }

        public String LIVES_ON_THIS_BRANCH(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " is on this branch.";
                    case GERMAN -> genie + " ist auf diesem Zweig.";
                    case SPANISH -> genie + " está en esta rama.";
                    case JAPANESE -> genie + " はこのブランチ上にあります。";
                    case CHINESE -> genie + " 位于此分支上。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " lives on this branch.";
                case GERMAN -> genie + " ist auf diesem Zweig zu Hause.";
                case SPANISH -> genie + " vive en esta rama.";
                case JAPANESE -> genie + " はこのブランチにいます。";
                case CHINESE -> genie + " 位于此分支上。";
            };
        }

        public String ITS_LINE_IS_THE_ONE_WITH_WORDS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Its line is the one with words";
                case GERMAN -> "Seine Linie ist die beschriftete";
                case SPANISH -> "Su línea es la que tiene texto";
                case JAPANESE -> "文字の付いた線がそのブランチです";
                case CHINESE -> "带文字的那条线就是它";
            };
        }

        public String CLICK_TO_LOOK_AT_ITS_LINE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Click to look at its line";
                case GERMAN -> "Klicken, um seine Linie anzusehen";
                case SPANISH -> "Haz clic para ver su línea";
                case JAPANESE -> "クリックでその線を表示";
                case CHINESE -> "点击查看它的线";
            };
        }

        public String WAKE_IT_ONCE_FIRST_ITS_SETTINGS_ARE_KEPT_IN_ITS_LAMP(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start " + genie + " once first. Its settings are kept in its lamp, which it gets when it first starts.";
                    case GERMAN -> "Starte " + genie + " zuerst einmal. Seine Einstellungen liegen in seiner Lampe, und die bekommt es beim ersten Start.";
                    case SPANISH -> "Inicia primero a " + genie + " una vez. Sus ajustes se guardan en su lámpara, que recibe la primera vez que se inicia.";
                    case JAPANESE -> "まず一度 " + genie + " を起動してください。設定はランプに保存されますが、ランプは初めて起動したときに作成されます。";
                    case CHINESE -> "请先启动 " + genie + " 一次。它的设置保存在它的灯里，而灯要在它第一次启动时才会创建。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Wake " + genie + " once first. Its settings are kept in its lamp, which it gets as it first wakes.";
                case GERMAN -> "Wecke " + genie + " zuerst einmal. Seine Einstellungen liegen in seiner Lampe, und die bekommt er beim ersten Aufwachen.";
                case SPANISH -> "Despierta primero a " + genie + " una vez. Sus ajustes se guardan en su lámpara, que recibe la primera vez que despierta.";
                case JAPANESE -> "まず一度 " + genie + " を起こしてください。設定はランプに保存されますが、ランプは初めて起きたときに作られます。";
                case CHINESE -> "请先唤醒 " + genie + " 一次。它的设置保存在它的神灯里，而神灯要在它第一次醒来时才会创建。";
            };
        }

        public String READING_ITS_SETTINGS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Reading its settings…";
                case GERMAN -> "Lese seine Einstellungen…";
                case SPANISH -> "Leyendo sus ajustes…";
                case JAPANESE -> "設定を読み込み中…";
                case CHINESE -> "正在读取它的设置…";
            };
        }

        public String SEND_IT_TO_SLEEP_TO_CHANGE_THESE(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stop " + genie + " to change these. While it is running, it keeps what it started with.";
                    case GERMAN -> "Stoppe " + genie + ", um das zu ändern. Solange es läuft, bleibt es so, wie es beim Start war.";
                    case SPANISH -> "Detén a " + genie + " para cambiar esto. Mientras está en marcha, mantiene lo que tenía al iniciarse.";
                    case JAPANESE -> "変更するには " + genie + " を停止してください。実行中は、起動時の設定のままです。";
                    case CHINESE -> "要修改这些设置，请先停止 " + genie + "。它在运行时会一直沿用启动时的设置。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Send " + genie + " to sleep to change these. While it is awake, it keeps what it woke with.";
                case GERMAN -> "Leg " + genie + " schlafen, um das zu ändern. Solange er wach ist, bleibt es so, wie es beim Aufwachen war.";
                case SPANISH -> "Duerme a " + genie + " para cambiar esto. Mientras está despierto, mantiene lo que tenía al despertar.";
                case JAPANESE -> "変更するには " + genie + " を眠らせてください。起きている間は、起きたときの設定のままです。";
                case CHINESE -> "要修改这些设置，请先让 " + genie + " 休眠。它醒着时会一直沿用醒来时的设置。";
            };
        }

        public String WHEN_IT_SAVES_BY_ITSELF() {
            return switch (lang.spoken()) {
                case ENGLISH -> "WHEN IT SAVES BY ITSELF";
                case GERMAN -> "WANN ER VON SELBST SICHERT";
                case SPANISH -> "CUÁNDO SE GUARDA SOLO";
                case JAPANESE -> "自動で保存するタイミング";
                case CHINESE -> "自动保存的时机";
            };
        }

        public String AS_IT_WAKES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "When it starts";
                    case GERMAN -> "Beim Start";
                    case SPANISH -> "Al iniciarse";
                    case JAPANESE -> "起動時";
                    case CHINESE -> "启动时";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "As it wakes";
                case GERMAN -> "Beim Aufwachen";
                case SPANISH -> "Al despertar";
                case JAPANESE -> "起きたとき";
                case CHINESE -> "醒来时";
            };
        }

        public String AFTER_IT_WENT_TO_SLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "After it stopped";
                    case GERMAN -> "Nach dem Stopp";
                    case SPANISH -> "Después de detenerse";
                    case JAPANESE -> "停止後";
                    case CHINESE -> "停止后";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "After it went to sleep";
                case GERMAN -> "Nachdem er eingeschlafen ist";
                case SPANISH -> "Después de dormirse";
                case JAPANESE -> "眠った後";
                case CHINESE -> "休眠后";
            };
        }

        public String BEFORE_EACH_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Before each job";
                case GERMAN -> "Vor jedem Auftrag";
                case SPANISH -> "Antes de cada tarea";
                case JAPANESE -> "ジョブを始める前";
                case CHINESE -> "每个任务开始前";
            };
        }

        public String AFTER_EACH_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "After each job";
                case GERMAN -> "Nach jedem Auftrag";
                case SPANISH -> "Después de cada tarea";
                case JAPANESE -> "ジョブを終えた後";
                case CHINESE -> "每个任务结束后";
            };
        }

        public String BEFORE_EACH_JOB_OR_QUESTION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Before each job or question";
                case GERMAN -> "Vor jedem Auftrag und jeder Frage";
                case SPANISH -> "Antes de cada tarea o pregunta";
                case JAPANESE -> "ジョブや質問に取りかかる前";
                case CHINESE -> "每个任务或问题开始前";
            };
        }

        public String AFTER_EACH_JOB_OR_ANSWER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "After each job or answer";
                case GERMAN -> "Nach jedem Auftrag und jeder Antwort";
                case SPANISH -> "Después de cada tarea o respuesta";
                case JAPANESE -> "ジョブを終えたり、答えたりした後";
                case CHINESE -> "每个任务结束或每次回答后";
            };
        }

        public String CHATS_ONCE_QUIET_FOR() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Chats, once quiet for";
                case GERMAN -> "Chats, nach einer Ruhe von";
                case SPANISH -> "Los chats, tras una calma de";
                case JAPANESE -> "チャットは、静かになってから";
                case CHINESE -> "聊天安静多久后保存";
            };
        }

        public String AFTER_EVERY_QUESTION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "After every question";
                case GERMAN -> "Nach jeder Frage";
                case SPANISH -> "Tras cada pregunta";
                case JAPANESE -> "質問のたびに";
                case CHINESE -> "每次提问后";
            };
        }

        /// How long a chat must be quiet, as a choice and in a sentence: "10 minutes", "1 hour".
        public String SPAN_OF_MINUTES(int minutes) {
            boolean hours = minutes >= 60 && minutes % 60 == 0;
            int count = hours ? minutes / 60 : minutes;
            return switch (lang.spoken()) {
                case ENGLISH -> count + (hours ? (count == 1 ? " hour" : " hours") : (count == 1 ? " minute" : " minutes"));
                case GERMAN -> count + (hours ? (count == 1 ? " Stunde" : " Stunden") : (count == 1 ? " Minute" : " Minuten"));
                case SPANISH -> count + (hours ? (count == 1 ? " hora" : " horas") : (count == 1 ? " minuto" : " minutos"));
                case JAPANESE -> count + (hours ? " 時間" : " 分");
                case CHINESE -> count + (hours ? " 小时" : " 分钟");
            };
        }

        public String QUESTIONS_ARE_SAVED_TOGETHER_ONCE_THE_CHAT_IS_QUIET(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The questions of a chat are saved together, once " + genie + " was asked nothing for this long, and also before a job begins and as it stops.";
                    case GERMAN -> "Die Fragen eines Chats werden zusammen gesichert, sobald " + genie + " so lange nichts gefragt wurde, und außerdem vor jedem Auftrag und beim Stopp.";
                    case SPANISH -> "Las preguntas de un chat se guardan juntas cuando " + genie + " pasa este tiempo sin que le pregunten nada, y también antes de empezar una tarea y al detenerse.";
                    case JAPANESE -> "チャットの質問は、" + genie + " がこの時間何も聞かれなかったときにまとめて保存されます。ジョブを始める前と停止時にも保存されます。";
                    case CHINESE -> "聊天中的问题会在 " + genie + " 这么久没被提问后一起保存；任务开始前和停止时也会保存。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "The questions of a chat are saved together, once " + genie + " was asked nothing for this "
                    + "long, and also before a job begins and as it goes to sleep.";
                case GERMAN -> "Die Fragen eines Chats werden zusammen gesichert, sobald " + genie + " so lange nichts gefragt wurde, und außerdem vor jedem Auftrag und beim Einschlafen.";
                case SPANISH -> "Las preguntas de un chat se guardan juntas cuando " + genie + " pasa este tiempo sin que le pregunten nada, y también antes de empezar una tarea y al dormirse.";
                case JAPANESE -> "チャットの質問は、" + genie + " がこの時間何も聞かれなかったときにまとめて保存されます。ジョブを始める前と眠るときにも保存されます。";
                case CHINESE -> "聊天中的问题会在 " + genie + " 这么久没被提问后一起保存；任务开始前和休眠时也会保存。";
            };
        }

        public String EACH_QUESTION_IS_SAVED_AS_A_JOB_IS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Each question is saved by itself, before and after, as the switches above say for a job. A large home directory makes every answer wait for it.";
                    case GERMAN -> "Jede Frage wird einzeln gesichert, davor und danach, so wie es die Schalter oben für einen Auftrag sagen. Bei einem großen Home-Verzeichnis wartet dann jede Antwort darauf.";
                    case SPANISH -> "Cada pregunta se guarda por separado, antes y después, como dicen los interruptores de arriba para una tarea. Con un directorio home grande, cada respuesta tiene que esperar a ese guardado.";
                    case JAPANESE -> "質問は一つずつ、前と後に、上のスイッチがジョブについて決めているとおりに保存されます。ホームディレクトリが大きいと、答えるたびに保存を待つことになります。";
                    case CHINESE -> "每个问题都会单独保存，前后各一次，与上面任务的开关设置相同。主目录很大时，每次回答都要等保存完成。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Each question is saved by itself, before and after, as the switches above say for a job. "
                    + "A large home makes every answer wait for it.";
                case GERMAN -> "Jede Frage wird einzeln gesichert, davor und danach, so wie es die Schalter oben für einen Auftrag sagen. Bei einem großen Zuhause wartet dann jede Antwort darauf.";
                case SPANISH -> "Cada pregunta se guarda por separado, antes y después, como dicen los interruptores de arriba para una tarea. Con un hogar grande, cada respuesta tiene que esperar a ese guardado.";
                case JAPANESE -> "質問は一つずつ、前と後に、上のスイッチがジョブについて決めているとおりに保存されます。ホームが大きいと、答えるたびに保存を待つことになります。";
                case CHINESE -> "每个问题都会单独保存，前后各一次，与上面任务的开关设置相同。主目录很大时，每次回答都要等保存完成。";
            };
        }

        public String FINISHES_A_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "finishes a job";
                case GERMAN -> "einen Auftrag beendet";
                case SPANISH -> "termina una tarea";
                case JAPANESE -> "ジョブを終える";
                case CHINESE -> "完成任务";
            };
        }

        public String BEGINS_A_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "begins a job";
                case GERMAN -> "einen Auftrag beginnt";
                case SPANISH -> "empieza una tarea";
                case JAPANESE -> "ジョブを始める";
                case CHINESE -> "开始任务";
            };
        }

        /// The end of "Saved whenever Juniper …", with `span` from [#SPAN_OF_MINUTES(int)].
        public String WAS_ASKED_NOTHING_FOR(String span) {
            return switch (lang.spoken()) {
                case ENGLISH -> "was asked nothing for " + span;
                case GERMAN -> span + " lang nichts gefragt wurde";
                case SPANISH -> "pasa " + span + " sin que le pregunten nada";
                case JAPANESE -> "何も聞かれないまま " + span + "たつ";
                case CHINESE -> "连续 " + span + "没被提问";
            };
        }

        public String A_JOB_IS_TOLD_WHAT_ITS_LAST_RUNS_SAID_AND_CHANGED() {
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "A job is told what its last runs said and changed from "
                    + "what was saved as they ended. Saving by hand works whatever these say.";
                case GERMAN -> "Ein Auftrag erfährt, was seine letzten Läufe gesagt und geändert haben, aus dem, was an ihrem Ende gesichert wurde. Von Hand sichern geht immer, ganz gleich, was hier eingestellt ist.";
                case SPANISH -> "A una tarea se le cuenta lo que dijeron y cambiaron sus últimas ejecuciones, a partir de lo que se guardó al terminar cada una. Guardar a mano funciona sea cual sea esta configuración.";
                case JAPANESE -> "ジョブには、直近の実行が何を言い、何を変えたかが、終了時に保存された内容をもとに伝えられます。手動での保存は、ここの設定に関係なくいつでもできます。";
                case CHINESE -> "任务会根据最近几次运行结束时保存的内容，了解它们说了什么、改了什么。无论这里如何设置，都可以随时手动保存。";
            };
        }

        public String HOW_LARGE_IT_MAY_GROW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "HOW LARGE IT MAY GROW";
                case GERMAN -> "WIE GROSS ER WERDEN DARF";
                case SPANISH -> "CUÁNTO PUEDE CRECER";
                case JAPANESE -> "履歴の上限サイズ";
                case CHINESE -> "历史可占用的空间";
            };
        }

        public String WHAT_A_MOMENT_HOLDS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "WHAT A SNAPSHOT HOLDS";
                    case GERMAN -> "WAS EIN SNAPSHOT ENTHÄLT";
                    case SPANISH -> "QUÉ GUARDA UNA INSTANTÁNEA";
                    case JAPANESE -> "スナップショットに含まれるもの";
                    case CHINESE -> "快照包含的内容";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "WHAT A MOMENT HOLDS";
                case GERMAN -> "WAS EIN STAND ENTHÄLT";
                case SPANISH -> "QUÉ GUARDA UN MOMENTO";
                case JAPANESE -> "時点に含まれるもの";
                case CHINESE -> "保存点包含的内容";
            };
        }

        public String ITS_HOME_THE_FILES_IT_MADE_ITS_NOTES_AND_ITS_CONVERSATIONS(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + "'s home directory: the files it made, its notes and its conversations, and the settings of its lamp. Going back brings all of these back together.";
                    case GERMAN -> "Das Home-Verzeichnis von " + genie + ": die Dateien, die es gemacht hat, seine Notizen und seine Gespräche, dazu die Einstellungen seiner Lampe. Beim Zurückgehen kommt all das gemeinsam zurück.";
                    case SPANISH -> "El directorio home de " + genie + ": los archivos que ha creado, sus notas y sus conversaciones, y los ajustes de su lámpara. Al volver atrás, todo esto vuelve a la vez.";
                    case JAPANESE -> genie + " のホームディレクトリ：作ったファイル、メモ、会話、そしてランプの設定。戻るときは、これらすべてが一緒に戻ります。";
                    case CHINESE -> genie + " 的主目录：它创建的文件、它的笔记和对话，以及它灯的设置。回退时，这些内容会一起恢复。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    genie + "'s home: the files it made, its notes and its conversations, "
                    + "and the settings of its lamp. Going back brings all of these back together.";
                case GERMAN -> "Das Zuhause von " + genie + ": die Dateien, die er gemacht hat, seine Notizen und seine Gespräche, dazu die Einstellungen seiner Lampe. Beim Zurückgehen kommt all das gemeinsam zurück.";
                case SPANISH -> "El hogar de " + genie + ": los archivos que ha creado, sus notas y sus conversaciones, y los ajustes de su lámpara. Al volver atrás, todo esto vuelve a la vez.";
                case JAPANESE -> genie + " のホーム：作ったファイル、メモ、会話、そしてランプの設定。戻るときは、これらすべてが一緒に戻ります。";
                case CHINESE -> genie + " 的主目录：它创建的文件、它的笔记和对话，以及它神灯的设置。回退时，这些内容会一起恢复。";
            };
        }

        public String ITS_SCHEDULE_COMES_BACK_TOO() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Its schedule comes back too: jobs added since are gone, and jobs removed since return. A job that runs once and already has does not run again. Everything on this computer outside the sandbox's lamp stays as it is.";
                    case GERMAN -> "Auch sein Zeitplan kommt zurück: Aufträge, die seitdem dazukamen, sind weg, und seitdem entfernte sind wieder da. Ein einmaliger Auftrag, der schon gelaufen ist, läuft nicht noch einmal. Alles auf diesem Rechner außerhalb der Lampe der Sandbox bleibt, wie es ist.";
                    case SPANISH -> "Su programación también vuelve: las tareas añadidas desde entonces desaparecen y las eliminadas regresan. Una tarea de una sola vez que ya se ejecutó no se repite. Todo lo que hay en este equipo fuera de la lámpara del sandbox se queda como está.";
                    case JAPANESE -> "スケジュールも元に戻ります。その後に追加したジョブはなくなり、削除したジョブは戻ります。一度だけのジョブがすでに実行済みなら、再び実行されることはありません。サンドボックスのランプの外にある、このコンピューター上のものはすべてそのままです。";
                    case CHINESE -> "它的计划也会一起恢复：此后添加的任务会消失，此后移除的任务会回来。已经运行过的一次性任务不会再次运行。这台电脑上沙箱的灯之外的一切都保持不变。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Its schedule comes back too: jobs added since are gone, and jobs removed since return. A job that runs once and already has does not run again. Everything on this computer outside the genie's lamp stays as it is.";
                case GERMAN -> "Auch sein Zeitplan kommt zurück: Aufträge, die seitdem dazukamen, sind weg, und seitdem entfernte sind wieder da. Ein einmaliger Auftrag, der schon gelaufen ist, läuft nicht noch einmal. Alles auf diesem Rechner außerhalb der Lampe des Dschinns bleibt, wie es ist.";
                case SPANISH -> "Su programación también vuelve: las tareas añadidas desde entonces desaparecen y las eliminadas regresan. Una tarea de una sola vez que ya se ejecutó no se repite. Todo lo que hay en este equipo fuera de la lámpara del genio se queda como está.";
                case JAPANESE -> "スケジュールも元に戻ります。その後に追加したジョブはなくなり、削除したジョブは戻ります。一度だけのジョブがすでに実行済みなら、再び実行されることはありません。ジーニーのランプの外にある、このコンピューター上のものはすべてそのままです。";
                case CHINESE -> "它的计划也会一起恢复：此后添加的任务会消失，此后移除的任务会回来。已经运行过的一次性任务不会再次运行。这台电脑上精灵神灯之外的一切都保持不变。";
            };
        }

        public String A_BRANCH_IS_A_LINE_OF_MOMENTS_WITH_A_HOME_OF_ITS_OWN(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "A branch is a line of snapshots with a home directory of its own, schedule and settings included, to try something without losing the rest. " + genie + " is on one at a time.";
                    case GERMAN -> "Ein Zweig ist eine Reihe von Snapshots mit eigenem Home-Verzeichnis, Zeitplan und Einstellungen inklusive, um etwas auszuprobieren, ohne den Rest zu verlieren. " + genie + " ist immer auf genau einem Zweig.";
                    case SPANISH -> "Una rama es una línea de instantáneas con su propio directorio home, programación y ajustes incluidos, para probar algo sin perder lo demás. " + genie + " está en una cada vez.";
                    case JAPANESE -> "ブランチとは、スケジュールや設定も含めた独自のホームディレクトリを持つ、スナップショットの連なりです。ほかを失わずに何かを試せます。" + genie + " は常にどれか 1 つのブランチ上にあります。";
                    case CHINESE -> "分支是一串拥有独立主目录（包括计划和设置）的快照，让你可以尝试新做法而不丢失其他内容。" + genie + " 每次只位于一个分支上。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "A branch is a line of moments with a home of its own, schedule and settings "
                    + "included, to try something without losing the rest. " + genie + " lives on one at a time.";
                case GERMAN -> "Ein Zweig ist eine Reihe von Ständen mit eigenem Zuhause, Zeitplan und Einstellungen inklusive, um etwas auszuprobieren, ohne den Rest zu verlieren. " + genie + " ist immer auf genau einem zu Hause.";
                case SPANISH -> "Una rama es una línea de momentos con su propio hogar, programación y ajustes incluidos, para probar algo sin perder lo demás. " + genie + " vive en una cada vez.";
                case JAPANESE -> "ブランチとは、スケジュールや設定も含めた独自のホームを持つ、時点の連なりです。ほかを失わずに何かを試せます。" + genie + " がいるのは、常にどれか 1 つのブランチです。";
                case CHINESE -> "分支是一串拥有独立主目录（包括计划和设置）的保存点，让你可以尝试新做法而不丢失其他内容。" + genie + " 每次只位于一个分支上。";
            };
        }

        public String SAVE_BY_HAND_BEFORE_SOMETHING_YOU_MIGHT_WANT_TO_UNDO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save by hand before something you might want to undo, such as a big change to a project.";
                case GERMAN -> "Sichere von Hand vor etwas, das du vielleicht rückgängig machen willst, etwa einer großen Änderung an einem Projekt.";
                case SPANISH -> "Guarda a mano antes de algo que quizá quieras deshacer, como un cambio grande en un proyecto.";
                case JAPANESE -> "元に戻したくなるかもしれない作業の前には、手動で保存しておきましょう。たとえば、プロジェクトに大きな変更を加える前などです。";
                case CHINESE -> "在做可能想撤销的事情之前，请手动保存，例如对项目做大改动之前。";
            };
        }

        public String NOTHING_IS_EVER_DELETED_ITS_HISTORY_MAY_GROW_WITHOUT_END(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Nothing is ever deleted: " + genie + "'s history may grow without end.";
                case GERMAN -> "Es wird nie etwas gelöscht: Der Verlauf von " + genie + " darf unbegrenzt wachsen.";
                case SPANISH -> "Nunca se elimina nada: el historial de " + genie + " puede crecer sin límite.";
                case JAPANESE -> "何も削除されません。" + genie + " の履歴は無制限に増えていきます。";
                case CHINESE -> "不会删除任何内容：" + genie + " 的历史可以无限增长。";
            };
        }

        public String ITS_HISTORY_MAY_GROW_BEYOND_ITS_FIRST_MOMENT(String genie, String size) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + "'s history may grow " + size + " beyond its first snapshot, on all branches together. Past that, each save deletes the snapshots saved longest ago; each branch keeps its newest.";
                    case GERMAN -> "Der Verlauf von " + genie + " darf über seinen ersten Snapshot hinaus um " + size + " wachsen, alle Zweige zusammen. Darüber hinaus löscht jede Sicherung die ältesten Snapshots; jeder Zweig behält seinen neuesten.";
                    case SPANISH -> "El historial de " + genie + " puede crecer " + size + " más allá de su primera instantánea, sumando todas las ramas. A partir de ahí, cada guardado elimina las instantáneas más antiguas; cada rama conserva la más reciente.";
                    case JAPANESE -> genie + " の履歴は、最初のスナップショットに加えて、全ブランチ合計で " + size + " まで増やせます。それを超えると、保存のたびに最も古いスナップショットから削除されます。各ブランチの最新のスナップショットは残ります。";
                    case CHINESE -> genie + " 的历史在第一个快照之外，所有分支合计最多可增长 " + size + "。超出后，每次保存都会删除最早的快照；每个分支都会保留最新的快照。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    genie + "'s history may grow " + size + " beyond its first moment, on all branches "
                    + "together. Past that, each save deletes the moments saved longest ago; each branch keeps its newest.";
                case GERMAN -> "Der Verlauf von " + genie + " darf über seinen ersten Stand hinaus um " + size + " wachsen, alle Zweige zusammen. Darüber hinaus löscht jede Sicherung die ältesten Stände; jeder Zweig behält seinen neuesten.";
                case SPANISH -> "El historial de " + genie + " puede crecer " + size + " más allá de su primer momento, sumando todas las ramas. A partir de ahí, cada guardado elimina los momentos más antiguos; cada rama conserva el más reciente.";
                case JAPANESE -> genie + " の履歴は、最初の時点に加えて、全ブランチ合計で " + size + " まで増やせます。それを超えると、保存のたびに最も古い時点から削除されます。各ブランチの最新の時点は残ります。";
                case CHINESE -> genie + " 的历史在第一个保存点之外，所有分支合计最多可增长 " + size + "。超出后，每次保存都会删除最早的保存点；每个分支都会保留最新的保存点。";
            };
        }

        public String THE_LAST_TIME_OILLAMP_DELETED_OLD_MOMENTS(int count, String freed, String taken, String most) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "The last time, oillamp deleted " + (count == 1 ? "one old snapshot" : count + " old snapshots") + " to stay within it, which freed " + freed + ". The history now takes " + taken + " of the " + most + " it may, its first snapshot included.";
                    case GERMAN -> "Beim letzten Mal hat oillamp " + (count == 1 ? "einen alten Snapshot" : count + " alte Snapshots") + " gelöscht, um im Rahmen zu bleiben, und so " + freed + " freigegeben. Der Verlauf belegt jetzt " + taken + " der erlaubten " + most + ", seinen ersten Snapshot eingerechnet.";
                    case SPANISH -> "La última vez, oillamp eliminó " + (count == 1 ? "una instantánea antigua" : count + " instantáneas antiguas") + " para no pasarse, lo que liberó " + freed + ". El historial ocupa ahora " + taken + " de los " + most + " que puede ocupar, incluida su primera instantánea.";
                    case JAPANESE -> "前回、oillamp は上限内に収めるために古いスナップショットを " + count + " 個削除し、" + freed + " を空けました。現在、履歴は最初のスナップショットを含めて、上限 " + most + " のうち " + taken + " を使っています。";
                    case CHINESE -> "上次 oillamp 为了不超出上限，删除了 " + count + " 个旧快照，释放了 " + freed + "。现在历史已占用上限 " + most + " 中的 " + taken + "（含第一个快照）。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "The last time, oillamp deleted " + (count == 1 ? "one old moment" : count + " old moments")
                    + " to stay within it, which freed " + freed + ". The history now takes "
                    + taken + " of the " + most + " it may, its first moment included.";
                case GERMAN -> "Beim letzten Mal hat oillamp " + (count == 1 ? "einen alten Stand" : count + " alte Stände") + " gelöscht, um im Rahmen zu bleiben, und so " + freed + " freigegeben. Der Verlauf belegt jetzt " + taken + " der erlaubten " + most + ", seinen ersten Stand eingerechnet.";
                case SPANISH -> "La última vez, oillamp eliminó " + (count == 1 ? "un momento antiguo" : count + " momentos antiguos") + " para no pasarse, lo que liberó " + freed + ". El historial ocupa ahora " + taken + " de los " + most + " que puede ocupar, incluido su primer momento.";
                case JAPANESE -> "前回、oillamp は上限内に収めるために古い時点を " + count + " 個削除し、" + freed + " を空けました。現在、履歴は最初の時点を含めて、上限 " + most + " のうち " + taken + " を使っています。";
                case CHINESE -> "上次 oillamp 为了不超出上限，删除了 " + count + " 个旧保存点，释放了 " + freed + "。现在历史已占用上限 " + most + " 中的 " + taken + "（含第一个保存点）。";
            };
        }

        public String TIDY_UP_NOW_ELLIPSIS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Tidy up now…";
                case GERMAN -> "Jetzt aufräumen…";
                case SPANISH -> "Ordenar ahora…";
                case JAPANESE -> "今すぐ整理…";
                case CHINESE -> "立即清理…";
            };
        }

        public String DELETE_WHAT_DOES_NOT_FIT_NOW_RATHER_THAN_AT_THE_NEXT_SAVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Delete what does not fit now, rather than at the next save. You are told first what that is";
                case GERMAN -> "Jetzt löschen, was nicht mehr passt, statt erst bei der nächsten Sicherung. Vorher erfährst du, was das ist";
                case SPANISH -> "Eliminar ahora lo que no cabe, en vez de esperar al próximo guardado. Antes se te dice qué es";
                case JAPANESE -> "次の保存を待たずに、収まらない分を今すぐ削除します。その前に対象を表示します";
                case CHINESE -> "现在就删除超出的部分，而不是等到下次保存。删除前会先告诉你具体是哪些";
            };
        }

        public String NEVER_DELETE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Never delete";
                case GERMAN -> "Nie löschen";
                case SPANISH -> "No eliminar nunca";
                case JAPANESE -> "削除しない";
                case CHINESE -> "从不删除";
            };
        }

        public String WHAT_SHOULD_THIS_MOMENT_BE_REMEMBERED_BY() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "What should this snapshot be remembered by? You may leave it empty.";
                    case GERMAN -> "Woran soll dieser Snapshot erinnern? Du kannst das Feld auch leer lassen.";
                    case SPANISH -> "¿Cómo quieres recordar esta instantánea? Puedes dejarlo vacío.";
                    case JAPANESE -> "このスナップショットにどんな説明を付けますか？空欄のままでも構いません。";
                    case CHINESE -> "要给这个快照写个什么说明？也可以留空。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "What should this moment be remembered by? You may leave it empty.";
                case GERMAN -> "Woran soll dieser Stand erinnern? Du kannst das Feld auch leer lassen.";
                case SPANISH -> "¿Cómo quieres recordar este momento? Puedes dejarlo vacío.";
                case JAPANESE -> "この時点にどんな説明を付けますか？空欄のままでも構いません。";
                case CHINESE -> "要给这个保存点写个什么说明？也可以留空。";
            };
        }

        public String SAVE_AS_IT_IS_NOW(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Save " + genie + " as it is now";
                case GERMAN -> genie + " im jetzigen Zustand sichern";
                case SPANISH -> "Guardar a " + genie + " tal como está ahora";
                case JAPANESE -> genie + " を今の状態で保存";
                case CHINESE -> "按当前状态保存 " + genie;
            };
        }

        public String WHAT_SHOULD_THE_NEW_BRANCH_BE_CALLED(String genie, String home) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "What should the new branch be called? Lowercase letters, digits, -, _ and ., such as rust-rewrite.\n" + genie + " stays on " + home + "; you can move it later, while it is stopped.";
                    case GERMAN -> "Wie soll der neue Zweig heißen? Kleinbuchstaben, Ziffern, -, _ und ., etwa rust-rewrite.\n" + genie + " bleibt auf " + home + "; du kannst es später verschieben, während es gestoppt ist.";
                    case SPANISH -> "¿Cómo se llamará la rama nueva? Letras minúsculas, cifras, -, _ y ., como rust-rewrite.\n" + genie + " se queda en " + home + "; puedes moverlo más tarde, mientras está detenido.";
                    case JAPANESE -> "新しいブランチの名前は？小文字の英字、数字、-、_、. が使えます。例：rust-rewrite\n" + genie + " は " + home + " 上にあります。停止中なら、あとで移せます。";
                    case CHINESE -> "新分支叫什么名字？可使用小写字母、数字、-、_ 和 .，例如 rust-rewrite。\n" + genie + " 仍留在 " + home + " 上；之后可以在它停止时再移动它。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "What should the new branch be called? Lowercase letters, digits, -, _ and ., such as rust-rewrite.\n"
                    + genie + " stays on " + home + "; you can move it later, while it sleeps.";
                case GERMAN -> "Wie soll der neue Zweig heißen? Kleinbuchstaben, Ziffern, -, _ und ., etwa rust-rewrite.\n" + genie + " bleibt auf " + home + "; du kannst ihn später umziehen lassen, während er schläft.";
                case SPANISH -> "¿Cómo se llamará la rama nueva? Letras minúsculas, cifras, -, _ y ., como rust-rewrite.\n" + genie + " se queda en " + home + "; puedes moverlo más tarde, mientras duerme.";
                case JAPANESE -> "新しいブランチの名前は？小文字の英字、数字、-、_、. が使えます。例：rust-rewrite\n" + genie + " は " + home + " にいたままです。眠っている間なら、あとで移せます。";
                case CHINESE -> "新分支叫什么名字？可使用小写字母、数字、-、_ 和 .，例如 rust-rewrite。\n" + genie + " 仍留在 " + home + " 上；之后可以在它休眠时再移动它。";
            };
        }

        public String START_A_BRANCH_FROM_THE_NEWEST_MOMENT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start a branch from the newest snapshot";
                    case GERMAN -> "Einen Zweig vom neuesten Snapshot aus beginnen";
                    case SPANISH -> "Empezar una rama desde la instantánea más reciente";
                    case JAPANESE -> "最新のスナップショットからブランチを作成";
                    case CHINESE -> "从最新的快照创建分支";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Start a branch from the newest moment";
                case GERMAN -> "Einen Zweig vom neuesten Stand aus beginnen";
                case SPANISH -> "Empezar una rama desde el momento más reciente";
                case JAPANESE -> "最新の時点からブランチを作成";
                case CHINESE -> "从最新的保存点创建分支";
            };
        }

        public String START_A_BRANCH_FROM_THIS_MOMENT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Start a branch from this snapshot";
                    case GERMAN -> "Einen Zweig von diesem Snapshot aus beginnen";
                    case SPANISH -> "Empezar una rama desde esta instantánea";
                    case JAPANESE -> "このスナップショットからブランチを作成";
                    case CHINESE -> "从此快照创建分支";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Start a branch from this moment";
                case GERMAN -> "Einen Zweig von diesem Stand aus beginnen";
                case SPANISH -> "Empezar una rama desde este momento";
                case JAPANESE -> "この時点からブランチを作成";
                case CHINESE -> "从此保存点创建分支";
            };
        }

        public String BRING_IT_BACK_TO_HOW_IT_WAS(String genie, String when) {
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Bring " + genie + " back to how it was " + when + "?\n"
                    + "Its files, conversations and schedule become what they were then. How it is now is kept, so you can return.";
                case GERMAN -> genie + " auf den Stand zurückbringen, wie er " + when + " war?\nSeine Dateien, seine Gespräche und sein Zeitplan werden wieder so, wie sie damals waren. Der jetzige Stand bleibt erhalten, du kannst also zurückkehren.";
                case SPANISH -> "¿Devolver a " + genie + " a como estaba " + when + "?\nSus archivos, sus conversaciones y su programación vuelven a ser como eran entonces. Cómo está ahora se conserva, así que puedes regresar.";
                case JAPANESE -> genie + " を" + when + "の状態に戻しますか？\nファイル、会話、スケジュールは当時のものになります。今の状態は残るので、また戻ってこられます。";
                case CHINESE -> "要将 " + genie + " 恢复到" + when + "时的状态吗？\n它的文件、对话和计划将变回当时的样子。当前状态会保留，你可以随时回来。";
            };
        }

        public String SLEEPS_WHILE_IT_GOES_BACK_AND_WAKES_AGAIN_AFTER(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " stops while it goes back, and starts again after.";
                    case GERMAN -> genie + " wird während des Zurückgehens gestoppt und danach wieder gestartet.";
                    case SPANISH -> genie + " se detiene mientras vuelve atrás, y después se inicia de nuevo.";
                    case JAPANESE -> genie + " は戻る間は停止し、終わったら再び起動します。";
                    case CHINESE -> genie + " 在回退期间会停止，完成后再启动。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " sleeps while it goes back, and wakes again after.";
                case GERMAN -> genie + " schläft, während er zurückgeht, und wacht danach wieder auf.";
                case SPANISH -> genie + " duerme mientras vuelve atrás, y después despierta otra vez.";
                case JAPANESE -> genie + " は戻る間は眠り、終わったらまた起きます。";
                case CHINESE -> genie + " 在回退期间会休眠，完成后再醒来。";
            };
        }

        public String GO_BACK_IN_TIME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Go back in time";
                case GERMAN -> "Zurück in der Zeit";
                case SPANISH -> "Volver en el tiempo";
                case JAPANESE -> "時間をさかのぼる";
                case CHINESE -> "回到过去";
            };
        }

        public String GO_BACK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Go back";
                case GERMAN -> "Zurückgehen";
                case SPANISH -> "Volver atrás";
                case JAPANESE -> "戻る";
                case CHINESE -> "回退";
            };
        }

        public String STAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stay";
                case GERMAN -> "Bleiben";
                case SPANISH -> "Quedarse";
                case JAPANESE -> "このままにする";
                case CHINESE -> "保持现状";
            };
        }

        public String MOVE_IT_TO_ANOTHER_BRANCH(String genie, String to, String from) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Move " + genie + " to " + to + "?\nIts files, conversations and schedule become those of the newest snapshot on " + to + ", and every save goes to " + to + " from now on.\nWhat changed since the newest snapshot on " + from + " is saved there first, so nothing is lost.";
                    case GERMAN -> genie + " nach " + to + " umziehen lassen?\nSeine Dateien, seine Gespräche und sein Zeitplan werden die des neuesten Snapshots auf " + to + ", und jede Sicherung landet ab jetzt auf " + to + ".\nWas sich seit dem neuesten Snapshot auf " + from + " geändert hat, wird vorher dort gesichert, es geht also nichts verloren.";
                    case SPANISH -> "¿Mover a " + genie + " a " + to + "?\nSus archivos, sus conversaciones y su programación pasan a ser los de la instantánea más reciente de " + to + ", y desde ahora cada guardado va a " + to + ".\nLo que cambió desde la instantánea más reciente de " + from + " se guarda antes allí, así que no se pierde nada.";
                    case JAPANESE -> genie + " を " + to + " に移しますか？\nファイル、会話、スケジュールは " + to + " の最新のスナップショットのものになり、今後の保存はすべて " + to + " に入ります。\n" + from + " の最新のスナップショット以降に変わった内容は、先にそちらに保存されるので、何も失われません。";
                    case CHINESE -> "要将 " + genie + " 移到 " + to + " 吗？\n它的文件、对话和计划将变成 " + to + " 上最新快照的内容，此后每次保存都会存到 " + to + "。\n自 " + from + " 上最新快照以来的更改会先保存在那里，因此不会丢失任何内容。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH ->
                    "Move " + genie + " to " + to + "?\n"
                    + "Its files, conversations and schedule become those of the newest moment on " + to
                    + ", and every save goes to " + to + " from now on.\n"
                    + "What changed since the newest moment on " + from + " is saved there first, so nothing is lost.";
                case GERMAN -> genie + " nach " + to + " umziehen lassen?\nSeine Dateien, seine Gespräche und sein Zeitplan werden die des neuesten Stands auf " + to + ", und jede Sicherung landet ab jetzt auf " + to + ".\nWas sich seit dem neuesten Stand auf " + from + " geändert hat, wird vorher dort gesichert, es geht also nichts verloren.";
                case SPANISH -> "¿Mover a " + genie + " a " + to + "?\nSus archivos, sus conversaciones y su programación pasan a ser los del momento más reciente de " + to + ", y desde ahora cada guardado va a " + to + ".\nLo que cambió desde el momento más reciente de " + from + " se guarda antes allí, así que no se pierde nada.";
                case JAPANESE -> genie + " を " + to + " に移しますか？\nファイル、会話、スケジュールは " + to + " の最新の時点のものになり、今後の保存はすべて " + to + " に入ります。\n" + from + " の最新の時点以降に変わった内容は、先にそちらに保存されるので、何も失われません。";
                case CHINESE -> "要将 " + genie + " 移到 " + to + " 吗？\n它的文件、对话和计划将变成 " + to + " 上最新保存点的内容，此后每次保存都会存到 " + to + "。\n自 " + from + " 上最新保存点以来的更改会先保存在那里，因此不会丢失任何内容。";
            };
        }

        public String MOVE_TO_ANOTHER_BRANCH() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Move to another branch";
                case GERMAN -> "Auf einen anderen Zweig umziehen";
                case SPANISH -> "Mover a otra rama";
                case JAPANESE -> "別のブランチに移す";
                case CHINESE -> "移到其他分支";
            };
        }

        public String MOVE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Move";
                case GERMAN -> "Umziehen";
                case SPANISH -> "Mover";
                case JAPANESE -> "移す";
                case CHINESE -> "移动";
            };
        }

        public String WOKE_UP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Started";
                    case GERMAN -> "Gestartet";
                    case SPANISH -> "Iniciado";
                    case JAPANESE -> "起動";
                    case CHINESE -> "已启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Woke up";
                case GERMAN -> "Aufgewacht";
                case SPANISH -> "Se despertó";
                case JAPANESE -> "起きた";
                case CHINESE -> "已醒来";
            };
        }

        public String WENT_TO_SLEEP() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Stopped";
                    case GERMAN -> "Gestoppt";
                    case SPANISH -> "Detenido";
                    case JAPANESE -> "停止";
                    case CHINESE -> "已停止";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Went to sleep";
                case GERMAN -> "Eingeschlafen";
                case SPANISH -> "Se durmió";
                case JAPANESE -> "眠った";
                case CHINESE -> "已休眠";
            };
        }

        public String SAVED_BY_HAND() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved by hand";
                case GERMAN -> "Von Hand gesichert";
                case SPANISH -> "Guardado a mano";
                case JAPANESE -> "手動で保存";
                case CHINESE -> "手动保存";
            };
        }

        public String BEFORE_IT_WENT_TO_WORK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Before it went to work";
                case GERMAN -> "Bevor er sich an die Arbeit machte";
                case SPANISH -> "Antes de ponerse a trabajar";
                case JAPANESE -> "作業を始める前";
                case CHINESE -> "开始工作前";
            };
        }

        public String DID_THE_JOB(String job) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Did the job: " + job;
                case GERMAN -> "Hat den Auftrag erledigt: " + job;
                case SPANISH -> "Hizo la tarea: " + job;
                case JAPANESE -> "ジョブを実行：" + job;
                case CHINESE -> "执行了任务：" + job;
            };
        }

        public String DID_A_SCHEDULED_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Did a scheduled job";
                case GERMAN -> "Hat einen geplanten Auftrag erledigt";
                case SPANISH -> "Hizo una tarea programada";
                case JAPANESE -> "スケジュールされたジョブを実行";
                case CHINESE -> "执行了计划任务";
            };
        }

        public String ANSWERED(String conversation) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Answered: " + conversation;
                case GERMAN -> "Hat geantwortet: " + conversation;
                case SPANISH -> "Respondió: " + conversation;
                case JAPANESE -> "回答：" + conversation;
                case CHINESE -> "已回答：" + conversation;
            };
        }

        public String ANSWERED_A_QUESTION() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Answered a question";
                case GERMAN -> "Hat eine Frage beantwortet";
                case SPANISH -> "Respondió una pregunta";
                case JAPANESE -> "質問に回答";
                case CHINESE -> "回答了一个问题";
            };
        }

        public String TALKED(String conversation) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Talked: " + conversation;
                case GERMAN -> "Hat sich unterhalten: " + conversation;
                case SPANISH -> "Conversó: " + conversation;
                case JAPANESE -> "会話：" + conversation;
                case CHINESE -> "交谈：" + conversation;
            };
        }

        public String TALKED_WITH_YOU() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Talked with you";
                case GERMAN -> "Hat mit dir geredet";
                case SPANISH -> "Habló contigo";
                case JAPANESE -> "あなたと会話";
                case CHINESE -> "与你交谈过";
            };
        }

        public String BEFORE_GOING_BACK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Before going back";
                case GERMAN -> "Vor dem Zurückgehen";
                case SPANISH -> "Antes de volver atrás";
                case JAPANESE -> "戻る前";
                case CHINESE -> "回退前";
            };
        }

        public String UNDID_GOING_BACK_TO_HOW_IT_WAS(String when) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Undid going back to how it was " + when;
                case GERMAN -> "Rückkehr zum Stand, wie er " + when + " war, rückgängig gemacht";
                case SPANISH -> "Deshizo la vuelta a como estaba " + when;
                case JAPANESE -> when + "の状態に戻したのを取り消し";
                case CHINESE -> "撤销了回到" + when + "时状态的操作";
            };
        }

        public String WENT_BACK_TO_HOW_IT_WAS(String when) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Went back to how it was " + when;
                case GERMAN -> "Zum Stand zurückgekehrt, wie er " + when + " war";
                case SPANISH -> "Volvió a como estaba " + when;
                case JAPANESE -> when + "の状態に戻った";
                case CHINESE -> "回到了" + when + "时的状态";
            };
        }

        public String WENT_BACK_TO_AN_EARLIER_MOMENT() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Went back to an earlier snapshot";
                    case GERMAN -> "Zu einem früheren Snapshot zurückgekehrt";
                    case SPANISH -> "Volvió a una instantánea anterior";
                    case JAPANESE -> "以前のスナップショットに戻った";
                    case CHINESE -> "回到了更早的快照";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Went back to an earlier moment";
                case GERMAN -> "Zu einem früheren Stand zurückgekehrt";
                case SPANISH -> "Volvió a un momento anterior";
                case JAPANESE -> "以前の時点に戻った";
                case CHINESE -> "回到了更早的保存点";
            };
        }

        public String BEFORE_IT_MOVED_TO_ANOTHER_BRANCH() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Before it moved to another branch";
                case GERMAN -> "Bevor er auf einen anderen Zweig umzog";
                case SPANISH -> "Antes de mudarse a otra rama";
                case JAPANESE -> "別のブランチに移る前";
                case CHINESE -> "移到其他分支前";
            };
        }

        public String SAVED_AS_ITS_SANDBOX_STARTED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved as its sandbox started";
                case GERMAN -> "Gesichert beim Start seiner Sandbox";
                case SPANISH -> "Guardado al iniciarse su sandbox";
                case JAPANESE -> "サンドボックスの起動時に保存";
                case CHINESE -> "沙箱启动时保存";
            };
        }

        public String SAVED_AFTER_ITS_SANDBOX_STOPPED() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved after its sandbox stopped";
                case GERMAN -> "Gesichert nach dem Ende seiner Sandbox";
                case SPANISH -> "Guardado después de que se detuviera su sandbox";
                case JAPANESE -> "サンドボックスの停止後に保存";
                case CHINESE -> "沙箱停止后保存";
            };
        }

        public String SAVED_AS_IT_BEGAN_ON_A_QUESTION_OR_A_JOB() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved as it began on a question or a job";
                case GERMAN -> "Gesichert, als er sich an eine Frage oder einen Auftrag machte";
                case SPANISH -> "Guardado al empezar con una pregunta o una tarea";
                case JAPANESE -> "質問やジョブに取りかかったときに保存";
                case CHINESE -> "开始处理问题或任务时保存";
            };
        }

        public String SAVED_ONCE_THE_CHAT_HAD_GONE_QUIET() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Saved once the chat had gone quiet";
                case GERMAN -> "Gesichert, als es im Chat ruhig geworden war";
                case SPANISH -> "Guardado cuando el chat se quedó en calma";
                case JAPANESE -> "チャットが落ち着いたときに保存";
                case CHINESE -> "聊天安静下来后保存";
            };
        }

        public String STOPPED_AND_SAID(String said) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Stopped. " + said;
                case GERMAN -> "Angehalten. " + said;
                case SPANISH -> "Detenida. " + said;
                case JAPANESE -> "停止。" + said;
                case CHINESE -> "已停止。" + said;
            };
        }

        public String FAILED_AND_SAID(String said) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Failed. " + said;
                case GERMAN -> "Fehlgeschlagen. " + said;
                case SPANISH -> "Falló. " + said;
                case JAPANESE -> "失敗。" + said;
                case CHINESE -> "失败。" + said;
            };
        }

        public String RAN_OUT_OF_TIME_AND_SAID(String said) {
            return switch (lang.spoken()) {
                case ENGLISH -> "Ran out of time. " + said;
                case GERMAN -> "Zeit abgelaufen. " + said;
                case SPANISH -> "Se quedó sin tiempo. " + said;
                case JAPANESE -> "時間切れ。" + said;
                case CHINESE -> "超时。" + said;
            };
        }

        public String KEPT_SO_THAT_GOING_BACK_CAN_BE_UNDONE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Kept so that going back can be undone";
                case GERMAN -> "Behalten, damit sich das Zurückgehen rückgängig machen lässt";
                case SPANISH -> "Conservado para poder deshacer la vuelta atrás";
                case JAPANESE -> "戻る操作を取り消せるように保存";
                case CHINESE -> "已保留，以便撤销回退";
            };
        }

        public String KEPT_AS_IT_WAS_WHEN_IT_MOVED_TO_ANOTHER_BRANCH() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Kept as it was when it moved to another branch";
                case GERMAN -> "So behalten, wie er beim Umzug auf einen anderen Zweig war";
                case SPANISH -> "Conservado tal como estaba al mudarse a otra rama";
                case JAPANESE -> "別のブランチに移ったときの状態で保存";
                case CHINESE -> "按移到其他分支时的状态保留";
            };
        }

        public String WAKES() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "starts";
                    case GERMAN -> "startet";
                    case SPANISH -> "se inicia";
                    case JAPANESE -> "起動する";
                    case CHINESE -> "启动";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "wakes";
                case GERMAN -> "aufwacht";
                case SPANISH -> "despierta";
                case JAPANESE -> "起きる";
                case CHINESE -> "醒来";
            };
        }

        public String ANSWERS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "answers";
                case GERMAN -> "antwortet";
                case SPANISH -> "responde";
                case JAPANESE -> "答える";
                case CHINESE -> "回答";
            };
        }

        public String BEGINS_TO_ANSWER() {
            return switch (lang.spoken()) {
                case ENGLISH -> "begins to answer";
                case GERMAN -> "zu antworten beginnt";
                case SPANISH -> "empieza a responder";
                case JAPANESE -> "答え始める";
                case CHINESE -> "开始回答";
            };
        }

        public String SLEEPS() {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "stops";
                    case GERMAN -> "stoppt";
                    case SPANISH -> "se detiene";
                    case JAPANESE -> "停止する";
                    case CHINESE -> "停止";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "sleeps";
                case GERMAN -> "einschläft";
                case SPANISH -> "se duerme";
                case JAPANESE -> "眠る";
                case CHINESE -> "休眠";
            };
        }

        public String ONE_OR_ANOTHER(List<String> names) {
            return switch (lang.spoken()) {
                case ENGLISH -> eitherInEnglish(names);
                case GERMAN -> eitherInGerman(names);
                case SPANISH -> eitherInSpanish(names);
                case JAPANESE -> eitherInJapanese(names);
                case CHINESE -> eitherInChinese(names);
            };
        }

        public String A_BRANCH_NEEDS_A_NAME() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A branch needs a name, such as rust-rewrite.";
                case GERMAN -> "Ein Zweig braucht einen Namen, etwa rust-rewrite.";
                case SPANISH -> "Una rama necesita un nombre, como rust-rewrite.";
                case JAPANESE -> "ブランチには名前が必要です。例：rust-rewrite";
                case CHINESE -> "分支需要一个名称，例如 rust-rewrite。";
            };
        }

        public String A_BRANCHS_NAME_IS_AT_MOST_SO_MANY_CHARACTERS_LONG(int most) {
            return switch (lang.spoken()) {
                case ENGLISH -> "A branch's name is at most " + most + " characters long.";
                case GERMAN -> "Der Name eines Zweigs ist höchstens " + most + " Zeichen lang.";
                case SPANISH -> "El nombre de una rama tiene como mucho " + most + " caracteres.";
                case JAPANESE -> "ブランチ名は " + most + " 文字以内です。";
                case CHINESE -> "分支名称最多 " + most + " 个字符。";
            };
        }

        public String A_BRANCHS_NAME_IS_MADE_OF_LOWERCASE_LETTERS_DIGITS_AND_SIGNS() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A branch's name is made of lowercase letters, digits, -, _ and ., and begins with a letter or a digit, such as rust-rewrite.";
                case GERMAN -> "Der Name eines Zweigs besteht aus Kleinbuchstaben, Ziffern, -, _ und . und beginnt mit einem Buchstaben oder einer Ziffer, etwa rust-rewrite.";
                case SPANISH -> "El nombre de una rama se compone de letras minúsculas, cifras, -, _ y ., y empieza por una letra o una cifra, como rust-rewrite.";
                case JAPANESE -> "ブランチ名には小文字の英字、数字、-、_、. が使え、英字か数字で始めます。例：rust-rewrite";
                case CHINESE -> "分支名称由小写字母、数字、-、_ 和 . 组成，并以字母或数字开头，例如 rust-rewrite。";
            };
        }

        public String A_BRANCHS_NAME_CANNOT_HOLD_TWO_DOTS_OR_END_IN_A_DOT_OR_LOCK() {
            return switch (lang.spoken()) {
                case ENGLISH -> "A branch's name cannot hold .., or end in . or .lock.";
                case GERMAN -> "Der Name eines Zweigs darf kein .. enthalten und nicht auf . oder .lock enden.";
                case SPANISH -> "El nombre de una rama no puede contener .., ni terminar en . o .lock.";
                case JAPANESE -> "ブランチ名には .. を含められず、. や .lock で終えることもできません。";
                case CHINESE -> "分支名称不能包含 ..，也不能以 . 或 .lock 结尾。";
            };
        }

        public String THERE_IS_A_BRANCH_CALLED_IT_ALREADY(String branch) {
            return switch (lang.spoken()) {
                case ENGLISH -> "There is a branch called " + branch + " already.";
                case GERMAN -> "Es gibt schon einen Zweig namens " + branch + ".";
                case SPANISH -> "Ya hay una rama llamada " + branch + ".";
                case JAPANESE -> branch + " という名前のブランチはすでにあります。";
                case CHINESE -> "已经有名为 " + branch + " 的分支了。";
            };
        }
    }

    /// Days and spans of time, as the pages say them; [DateWordingUtil] says which of them fits.
    public record Dates(Lang lang) {
        public String TODAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Today";
                case GERMAN -> "Heute";
                case SPANISH -> "Hoy";
                case JAPANESE -> "今日";
                case CHINESE -> "今天";
            };
        }

        public String TOMORROW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Tomorrow";
                case GERMAN -> "Morgen";
                case SPANISH -> "Mañana";
                case JAPANESE -> "明日";
                case CHINESE -> "明天";
            };
        }

        public String YESTERDAY() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Yesterday";
                case GERMAN -> "Gestern";
                case SPANISH -> "Ayer";
                case JAPANESE -> "昨日";
                case CHINESE -> "昨天";
            };
        }

        public String DAY(LocalDate day) {
            return switch (lang.spoken()) {
                case ENGLISH -> DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH).format(day);
                case GERMAN -> DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN).format(day);
                case SPANISH -> DateTimeFormatter.ofPattern("EEEE d 'de' MMMM", Locale.of("es")).format(day);
                case JAPANESE -> DateTimeFormatter.ofPattern("M月d日（E）", Locale.JAPANESE).format(day);
                case CHINESE -> DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINESE).format(day);
            };
        }

        public String TODAY_IN_A_SENTENCE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "today";
                case GERMAN -> "heute";
                case SPANISH -> "hoy";
                case JAPANESE -> "今日";
                case CHINESE -> "今天";
            };
        }

        public String TOMORROW_IN_A_SENTENCE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "tomorrow";
                case GERMAN -> "morgen";
                case SPANISH -> "mañana";
                case JAPANESE -> "明日";
                case CHINESE -> "明天";
            };
        }

        public String YESTERDAY_IN_A_SENTENCE() {
            return switch (lang.spoken()) {
                case ENGLISH -> "yesterday";
                case GERMAN -> "gestern";
                case SPANISH -> "ayer";
                case JAPANESE -> "昨日";
                case CHINESE -> "昨天";
            };
        }

        public String ON_DAY(String date) {
            return switch (lang.spoken()) {
                case ENGLISH -> "on " + date;
                case GERMAN -> "am " + date;
                case SPANISH -> "el " + date;
                case JAPANESE -> date;
                case CHINESE -> date;
            };
        }

        public String SHORT_DAY(LocalDate day) {
            return switch (lang.spoken()) {
                case ENGLISH -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH).format(day);
                case GERMAN -> DateTimeFormatter.ofPattern("EEE, d. MMM", Locale.GERMAN).format(day);
                case SPANISH -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.of("es")).format(day);
                case JAPANESE -> DateTimeFormatter.ofPattern("M/d（E）", Locale.JAPANESE).format(day);
                case CHINESE -> DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINESE).format(day);
            };
        }

        public String NOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "now";
                case GERMAN -> "jetzt";
                case SPANISH -> "ahora";
                case JAPANESE -> "今";
                case CHINESE -> "现在";
            };
        }

        public String IN_MINUTES(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "in " + count + (count == 1 ? " minute" : " minutes");
                case GERMAN -> "in " + count + (count == 1 ? " Minute" : " Minuten");
                case SPANISH -> "dentro de " + count + (count == 1 ? " minuto" : " minutos");
                case JAPANESE -> count + " 分後";
                case CHINESE -> count + " 分钟后";
            };
        }

        public String IN_HOURS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "in " + count + (count == 1 ? " hour" : " hours");
                case GERMAN -> "in " + count + (count == 1 ? " Stunde" : " Stunden");
                case SPANISH -> "dentro de " + count + (count == 1 ? " hora" : " horas");
                case JAPANESE -> count + " 時間後";
                case CHINESE -> count + " 小时后";
            };
        }

        public String IN_DAYS(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> "in " + count + (count == 1 ? " day" : " days");
                case GERMAN -> "in " + count + (count == 1 ? " Tag" : " Tagen");
                case SPANISH -> "dentro de " + count + (count == 1 ? " día" : " días");
                case JAPANESE -> count + " 日後";
                case CHINESE -> count + " 天后";
            };
        }

        public String JUST_NOW() {
            return switch (lang.spoken()) {
                case ENGLISH -> "just now";
                case GERMAN -> "gerade eben";
                case SPANISH -> "hace un momento";
                case JAPANESE -> "たった今";
                case CHINESE -> "刚刚";
            };
        }

        public String MINUTES_AGO(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count + (count == 1 ? " minute ago" : " minutes ago");
                case GERMAN -> "vor " + count + (count == 1 ? " Minute" : " Minuten");
                case SPANISH -> "hace " + count + (count == 1 ? " minuto" : " minutos");
                case JAPANESE -> count + " 分前";
                case CHINESE -> count + " 分钟前";
            };
        }

        public String HOURS_AGO(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count + (count == 1 ? " hour ago" : " hours ago");
                case GERMAN -> "vor " + count + (count == 1 ? " Stunde" : " Stunden");
                case SPANISH -> "hace " + count + (count == 1 ? " hora" : " horas");
                case JAPANESE -> count + " 時間前";
                case CHINESE -> count + " 小时前";
            };
        }

        public String DAYS_AGO(int count) {
            return switch (lang.spoken()) {
                case ENGLISH -> count + (count == 1 ? " day ago" : " days ago");
                case GERMAN -> "vor " + count + (count == 1 ? " Tag" : " Tagen");
                case SPANISH -> "hace " + count + (count == 1 ? " día" : " días");
                case JAPANESE -> count + " 日前";
                case CHINESE -> count + " 天前";
            };
        }

        public String AT(String date, String time) {
            return switch (lang.spoken()) {
                case ENGLISH -> date + " at " + time;
                case GERMAN -> date + " um " + time;
                case SPANISH -> date + " a " + hourInSpanish(time);
                case JAPANESE -> date + " " + time;
                case CHINESE -> date + " " + time;
            };
        }
    }

    /// The words of the part of a genie's access page that sets the model it answers with: the
    /// one every genie shares, or one of its own.
    public record ModelPart(Lang lang) {
        public String WHICH_MODEL_ANSWERS_WITH(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Which model " + genie + " answers with: the one all your sandboxes share, or one of its own.";
                    case GERMAN -> "Mit welchem Modell " + genie + " antwortet: mit dem, das alle deine Sandboxes teilen, oder mit einem eigenen.";
                    case SPANISH -> "Con qué modelo responde " + genie + ": el que comparten todos tus sandboxes o uno propio.";
                    case JAPANESE -> genie + " が応答に使うモデルです。すべてのサンドボックスで共通のモデルか、このサンドボックス専用のモデルを選べます。";
                    case CHINESE -> genie + " 用哪个模型回答：所有沙箱共用的模型，或它自己的模型。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Which model " + genie + " answers with: the one all your genies share, or one of its own.";
                case GERMAN -> "Mit welchem Modell " + genie + " antwortet: mit dem, das alle deine Dschinns teilen, oder mit einem eigenen.";
                case SPANISH -> "Con qué modelo responde " + genie + ": el que comparten todos tus genios o uno propio.";
                case JAPANESE -> genie + " が応答に使うモデルです。すべてのジーニーで共通のモデルか、このジーニー専用のモデルを選べます。";
                case CHINESE -> genie + " 用哪个模型回答：所有精灵共用的模型，或它自己的模型。";
            };
        }

        /// The choice of the model every genie shares.
        public String APP_DEFAULT() {
            return switch (lang.spoken()) {
                case ENGLISH -> "App default";
                case GERMAN -> "App-Standard";
                case SPANISH -> "Predeterminado de la app";
                case JAPANESE -> "アプリの既定";
                case CHINESE -> "应用默认";
            };
        }

        /// The choice of a model of the genie's own.
        public String OWN_MODEL() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Own model";
                case GERMAN -> "Eigenes Modell";
                case SPANISH -> "Modelo propio";
                case JAPANESE -> "専用モデル";
                case CHINESE -> "专属模型";
            };
        }

        /// What the app default is, for the genie that goes by it: `where` is one of [#AT_EDEN_AI],
        /// [#ON_THE_SERVER_AT] and [#ON_THIS_COMPUTER_AT].
        public String THE_APP_DEFAULT_IS(String genie, String model, String where) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " answers with " + model + " " + where + ", as the settings every sandbox shares say. Change it there.";
                    case GERMAN -> genie + " antwortet mit " + model + " " + where + ", wie es die Einstellungen aller Sandboxes festlegen. Ändere es dort.";
                    case SPANISH -> genie + " responde con " + model + " " + where + ", según los ajustes que comparten todos los sandboxes. Cámbialo allí.";
                    case JAPANESE -> genie + " は、すべてのサンドボックスで共通の設定どおり、" + where + "の " + model + " で応答します。変更はそちらで行ってください。";
                    case CHINESE -> genie + " 按所有沙箱共用的设置，使用" + where + "的 " + model + " 回答。如需更改，请到那里设置。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " answers with " + model + " " + where + ", as the settings every genie shares say. Change it there.";
                case GERMAN -> genie + " antwortet mit " + model + " " + where + ", wie es die Einstellungen aller Dschinns festlegen. Ändere es dort.";
                case SPANISH -> genie + " responde con " + model + " " + where + ", según los ajustes que comparten todos los genios. Cámbialo allí.";
                case JAPANESE -> genie + " は、すべてのジーニーで共通の設定どおり、" + where + "の " + model + " で応答します。変更はそちらで行ってください。";
                case CHINESE -> genie + " 按所有精灵共用的设置，使用" + where + "的 " + model + " 回答。如需更改，请到那里设置。";
            };
        }

        /// The same, while the settings every genie shares name no model yet.
        public String THE_APP_DEFAULT_NAMES_NO_MODEL_YET(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> genie + " uses the settings every sandbox shares, which name no model yet. Choose one there.";
                    case GERMAN -> genie + " richtet sich nach den Einstellungen aller Sandboxes, die noch kein Modell nennen. Wähle dort eines.";
                    case SPANISH -> genie + " se rige por los ajustes que comparten todos los sandboxes, que aún no indican ningún modelo. Elige uno allí.";
                    case JAPANESE -> genie + " は、すべてのサンドボックスで共通の設定に従いますが、そこではまだモデルが決まっていません。そちらで選んでください。";
                    case CHINESE -> genie + " 使用所有沙箱共用的设置，但那里还没有指定模型。请先到那里选择一个。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " goes by the settings every genie shares, which name no model yet. Choose one there.";
                case GERMAN -> genie + " richtet sich nach den Einstellungen aller Dschinns, die noch kein Modell nennen. Wähle dort eines.";
                case SPANISH -> genie + " se rige por los ajustes que comparten todos los genios, que aún no indican ningún modelo. Elige uno allí.";
                case JAPANESE -> genie + " は、すべてのジーニーで共通の設定に従いますが、そこではまだモデルが決まっていません。そちらで選んでください。";
                case CHINESE -> genie + " 使用所有精灵共用的设置，但那里还没有指定模型。请先到那里选择一个。";
            };
        }

        public String AT_EDEN_AI() {
            return switch (lang.spoken()) {
                case ENGLISH -> "at Eden AI";
                case GERMAN -> "bei Eden AI";
                case SPANISH -> "en Eden AI";
                case JAPANESE -> "Eden AI";
                case CHINESE -> "Eden AI";
            };
        }

        public String ON_THE_SERVER_AT(String address) {
            return switch (lang.spoken()) {
                case ENGLISH -> "on the server at " + address;
                case GERMAN -> "auf dem Server unter " + address;
                case SPANISH -> "en el servidor de " + address;
                case JAPANESE -> address + " のサーバー";
                case CHINESE -> address + " 处的服务器";
            };
        }

        public String ON_THIS_COMPUTER_AT(String address) {
            return switch (lang.spoken()) {
                case ENGLISH -> "on this computer at " + address;
                case GERMAN -> "auf diesem Rechner unter " + address;
                case SPANISH -> "en este equipo, en " + address;
                case JAPANESE -> "このコンピューター（" + address + "）";
                case CHINESE -> "本机（" + address + "）";
            };
        }

        /// What the own model means, and when a change reaches the genie.
        public String ONLY_ANSWERS_WITH_THIS_MODEL(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Only " + genie + " answers with this model; your other sandboxes keep the app default. A new model or key reaches " + genie + " from its next message on, a new place or address when it next starts.";
                    case GERMAN -> "Nur " + genie + " antwortet mit diesem Modell; deine anderen Sandboxes behalten den App-Standard. Ein neues Modell oder ein neuer Schlüssel erreicht " + genie + " ab der nächsten Nachricht, ein neuer Ort oder eine neue Adresse, sobald sie wieder startet.";
                    case SPANISH -> "Solo " + genie + " responde con este modelo; tus otros sandboxes conservan el valor de la app. Un modelo o una clave nuevos le llegan a " + genie + " desde su siguiente mensaje; un lugar o una dirección nuevos, cuando vuelva a iniciarse.";
                    case JAPANESE -> "このモデルで応答するのは " + genie + " だけで、ほかのサンドボックスはアプリの既定のままです。新しいモデルとキーは次のメッセージから、新しい場所・アドレスは次に起動したときから " + genie + " に反映されます。";
                    case CHINESE -> "只有 " + genie + " 使用这个模型，你的其他沙箱仍使用应用默认。新的模型或密钥从它的下一条消息起生效；新的位置或地址，则在它下次启动时生效。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Only " + genie + " answers with this model; your other genies keep the app default. A new model or key reaches " + genie + " from its next message on, a new place or address when it next wakes.";
                case GERMAN -> "Nur " + genie + " antwortet mit diesem Modell; deine anderen Dschinns behalten den App-Standard. Ein neues Modell oder ein neuer Schlüssel erreicht " + genie + " ab seiner nächsten Nachricht, ein neuer Ort oder eine neue Adresse, sobald er wieder aufwacht.";
                case SPANISH -> "Solo " + genie + " responde con este modelo; tus otros genios conservan el valor de la app. Un modelo o una clave nuevos le llegan a " + genie + " desde su siguiente mensaje; un lugar o una dirección nuevos, cuando vuelva a despertar.";
                case JAPANESE -> "このモデルで応答するのは " + genie + " だけで、ほかのジーニーはアプリの既定のままです。新しいモデルとキーは次のメッセージから、新しい場所・アドレスは次に起きたときから " + genie + " に反映されます。";
                case CHINESE -> "只有 " + genie + " 使用这个模型，你的其他精灵仍使用应用默认。新的模型或密钥从它的下一条消息起生效；新的位置或地址，则在它下次醒来时生效。";
            };
        }

        /// Under the title of its own model's card, in the advanced way.
        public String WHERE_ITS_MODEL_RUNS_AND_HOW_IT_REACHES_IT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Where the model of " + genie + " runs, and how it reaches it.";
                    case GERMAN -> "Wo das Modell von " + genie + " läuft und wie sie es erreicht.";
                    case SPANISH -> "Dónde se ejecuta el modelo de " + genie + " y cómo lo alcanza.";
                    case JAPANESE -> genie + " のモデルが動く場所と、そこへの接続方法です。";
                    case CHINESE -> genie + " 的模型在哪里运行，以及如何连接它。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Where the model of " + genie + " runs, and how it reaches it.";
                case GERMAN -> "Wo das Modell von " + genie + " läuft und wie er es erreicht.";
                case SPANISH -> "Dónde se ejecuta el modelo de " + genie + " y cómo lo alcanza.";
                case JAPANESE -> genie + " のモデルが動く場所と、そこへの接続方法です。";
                case CHINESE -> genie + " 的模型在哪里运行，以及如何连接它。";
            };
        }

        /// Under the title of its own model's card, in the simple way.
        public String GENIES_SETS_UP_A_MODEL_ON_THIS_COMPUTER_FOR_IT(String genie) {
            if (lang.tone() == Tone.TECHNICAL) {
                return switch (lang.spoken()) {
                    case ENGLISH -> "Oillamp - GUI sets up a model on this computer for " + genie + ", with Ollama.";
                    case GERMAN -> "Oillamp - GUI richtet für " + genie + " mit Ollama ein Modell auf diesem Rechner ein.";
                    case SPANISH -> "Oillamp - GUI prepara con Ollama un modelo en este equipo para " + genie + ".";
                    case JAPANESE -> "Oillamp - GUI が Ollama で、このコンピューターに " + genie + " 用のモデルを用意します。";
                    case CHINESE -> "Oillamp - GUI 用 Ollama 在这台电脑上为 " + genie + " 准备一个模型。";
                };
            }
            return switch (lang.spoken()) {
                case ENGLISH -> "Genies sets up a model on this computer for " + genie + ", with Ollama.";
                case GERMAN -> "Genies richtet für " + genie + " mit Ollama ein Modell auf diesem Rechner ein.";
                case SPANISH -> "Genies prepara con Ollama un modelo en este equipo para " + genie + ".";
                case JAPANESE -> "Genies が Ollama で、このコンピューターに " + genie + " 用のモデルを用意します。";
                case CHINESE -> "Genies 用 Ollama 在这台电脑上为 " + genie + " 准备一个模型。";
            };
        }

        public String IT_USES(String genie, String model) {
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " uses " + model + ".";
                case GERMAN -> genie + " nutzt " + model + ".";
                case SPANISH -> genie + " usa " + model + ".";
                case JAPANESE -> genie + " は " + model + " を使っています。";
                case CHINESE -> genie + " 正在使用 " + model + "。";
            };
        }

        public String IT_CAN_REACH_ITS_MODEL(String genie) {
            return switch (lang.spoken()) {
                case ENGLISH -> genie + " can reach its model.";
                case GERMAN -> genie + " erreicht sein Modell.";
                case SPANISH -> genie + " puede alcanzar su modelo.";
                case JAPANESE -> genie + " はモデルに接続できます。";
                case CHINESE -> genie + " 可以连接到它的模型。";
            };
        }
    }

    /// The words of the parts of the window that several pages share.
    public record Parts(Lang lang) {
        public String NO() {
            return switch (lang.spoken()) {
                case ENGLISH -> "No";
                case GERMAN -> "Nein";
                case SPANISH -> "No";
                case JAPANESE -> "いいえ";
                case CHINESE -> "否";
            };
        }

        public String YES() {
            return switch (lang.spoken()) {
                case ENGLISH -> "Yes";
                case GERMAN -> "Ja";
                case SPANISH -> "Sí";
                case JAPANESE -> "はい";
                case CHINESE -> "是";
            };
        }
    }
}

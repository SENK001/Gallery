package com.senk.gallery.data.smart

import java.util.Locale

/**
 * 智能分类的固定类别与标签映射。
 *
 * 声明顺序即相册页展示顺序。标签**精确匹配**（统一 lowercase），不做子串匹配：
 * ML Kit 的 400 个标签里 `Hot dog` 与 `Dog` 同时存在，子串匹配会把热狗误归到动物。
 *
 * 标签表取自 ML Kit `image-labeling:17.0.9` 内置模型的 `labels-en.txt`；
 * 未列入的标签不分类（照片记 `category = NULL`），后续换引擎时另建对应标签表。
 */
enum class SmartCategory(
    val code: String,
    val displayName: String,
    private val labels: Set<String>,
) {

    PERSON(
        "person",
        "人物",
        setOf(
            "Person", "Selfie", "Smile", "Human", "Baby", "Child", "Bride", "Groom",
            "Dude", "Youth", "Crowd", "Grandparent", "Model", "Soldier", "Musician",
            "Singer", "Boxer", "Clown", "Joker", "Superhero", "Supervillain", "Militia",
            "Beard", "Moustache", "Laugh",
        ),
    ),
    ANIMAL(
        "animal",
        "动物",
        setOf(
            "Animal", "Pet", "Dog", "Cat", "Bird", "Horse", "Cattle", "Bull", "Bear",
            "Insect", "Butterfly", "Penguin", "Monkey", "Primate", "Turtle", "Crocodile",
            "Seal", "Duck", "Waterfowl", "Sphynx", "Ragdoll", "Dalmatian",
            "Shetland sheepdog", "Cairn terrier", "Basset hound", "Cavalier", "Shikoku",
            "Pixie-bob", "Gerbil", "Dinosaur",
        ),
    ),
    FOOD(
        "food",
        "美食",
        setOf(
            "Food", "Fast food", "Cuisine", "Meal", "Lunch", "Supper", "Pizza", "Sushi",
            "Cake", "Bread", "Fruit", "Vegetable", "Cheeseburger", "Hot dog", "Coffee",
            "Cappuccino", "Juice", "Wine", "Cookie", "Gelato", "Pie", "Couscous", "Pho",
            "Bento", "Alcohol", "Cola", "Picnic",
        ),
    ),
    SCENERY(
        "scenery",
        "风景",
        setOf(
            "Sky", "Sunset", "Mountain", "Beach", "Lake", "River", "Waterfall", "Canyon",
            "Desert", "Dune", "Glacier", "Cliff", "Rainbow", "Fog", "Storm", "Iceberg",
            "Volcano", "Swamp", "Cave", "Aurora", "Moon", "Star", "Space", "Nebula",
            "Comet", "Park", "Field", "Prairie", "Reef", "Underwater", "Pier", "Sand",
            "Rock", "Jungle", "Forest",
        ),
    ),
    BUILDING(
        "building",
        "建筑",
        setOf(
            "Building", "Bridge", "Tower", "Skyscraper", "Palace", "Castle", "Cathedral",
            "Church", "Temple", "Mosque", "Barn", "Factory", "Museum", "Stadium", "Room",
            "Kitchen", "Bathroom", "Bedroom", "Roof", "Wall", "Stairs", "Countertop",
            "Cabinetry", "Monument", "Ruins", "Dam", "Ferris wheel", "Playground", "Pool",
            "Lighthouse",
        ),
    ),
    VEHICLE(
        "vehicle",
        "车辆",
        setOf(
            "Vehicle", "Car", "Bus", "Train", "Airplane", "Aircraft", "Airliner",
            "Helicopter", "Motorcycle", "Bicycle", "Boat", "Sailboat", "Speedboat",
            "Submarine", "Tractor", "Van", "Wheel", "Tire", "Rickshaw", "Unicycle", "Sled",
            "Canoe", "Kayak", "Skiff", "Frigate", "Brig", "Shipwreck", "Odometer",
            "Windshield", "Bumper", "Helmet", "Aviation", "Longboard", "Skateboard",
        ),
    ),
    PLANT(
        "plant",
        "植物",
        setOf(
            "Plant", "Flower", "Flowerpot", "Garden", "Flora", "Petal", "Branch", "Twig",
            "Wreath",
        ),
    ),
    DOCUMENT(
        "document",
        "文档",
        setOf(
            "Screenshot", "Web page", "Newspaper", "Paper", "Menu", "Receipt", "Passport",
            "Whiteboard", "Blackboard", "Presentation", "Poster", "News", "Comics",
            "Fiction", "Icon",
        ),
    ),
    ;

    companion object {

        private val BY_LABEL: Map<String, SmartCategory> = buildMap {
            values().forEach { category ->
                category.labels.forEach { label ->
                    put(label.lowercase(Locale.ROOT), category)
                }
            }
        }

        fun fromCode(code: String?): SmartCategory? =
            values().firstOrNull { it.code == code }

        /**
         * 从引擎标签里选出置信度最高的命中类别；低置信度与未知标签忽略。
         *
         * 同置信度时按枚举声明顺序取前者，保证结果稳定。
         */
        fun resolve(labels: List<LabelResult>, threshold: Float = 0.5f): SmartCategory? {
            var best: SmartCategory? = null
            var bestConfidence = -1f
            labels.forEach { result ->
                if (result.confidence < threshold) {
                    return@forEach
                }
                val category = BY_LABEL[result.text.trim().lowercase(Locale.ROOT)]
                    ?: return@forEach
                val better = result.confidence > bestConfidence ||
                    (result.confidence == bestConfidence &&
                        (best == null || category.ordinal < best!!.ordinal))
                if (better) {
                    best = category
                    bestConfidence = result.confidence
                }
            }
            return best
        }
    }
}

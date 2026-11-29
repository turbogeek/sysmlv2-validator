/* KerML relationships declared as members of their own (KerML 8.2.3.3, 8.2.4.1, 8.2.4.3.1).
   Exercises: 'conjugation ... conjugate ... conjugates' and 'conjugate ... ~' (CONJUGATION, CONJUGATE),
   'disjoining ... disjoint ... from' (DISJOINING), 'specialization ... typing ... typed by' and 'typing ... :' (TYPING),
   'featuring ... of ... by' and 'featuring ... by' (FEATURING), 'inverting ... inverse ... of' and 'inverse ... of'
   (INVERTING), a feature chained with 'chains' (CHAINS, featureRelationship) and 'conjugates' with a feature chain. */
package KermlRelationshipMembers {
    type Original specializes Base::Anything;
    type Conjugate1 specializes Base::Anything;
    type Conjugate2 specializes Base::Anything;
    conjugation c1 conjugate Conjugate1 conjugates Original;
    conjugate Conjugate2 ~ Original;

    class Bob;
    class Fridge;
    disjoining d1 disjoint Bob from Fridge;
    disjoint Fridge from Bob;

    class Kitchen {
        feature fridge : Fridge;
        feature owner;
    }
    feature beer;
    specialization t1 typing beer typed by Fridge;
    typing Kitchen::owner : Bob;
    featuring f1 of beer by Kitchen;
    featuring Kitchen::owner by Kitchen;

    class Pet { feature keeper : Bob; }
    class Owner { feature pet : Pet; }
    inverse Owner::pet of Pet::keeper;
    inverting inv1 inverse Pet::keeper of Owner::pet;

    class House {
        feature kitchen : Kitchen;
        feature cold chains kitchen.fridge;
        feature flipped conjugates kitchen.fridge;
    }
}
